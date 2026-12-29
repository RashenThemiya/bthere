package com.jobhub.service.customer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jobhub.entity.job.BookingDispatchEvent;
import io.jsonwebtoken.Jwts;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.*;
import java.util.*;

/** FCM HTTP v1 with short-lived OAuth service-account credentials. */
@Component
public class BookingPushGateway {
    /**
     * Event types shown as a visible notification (title, body); every other type is a silent data message the
     * app handles in the background (for example OFFER_CANCELLED revoking an offer).
     */
    static final Map<String,String[]> VISIBLE=Map.ofEntries(
            Map.entry("BOOKING_OFFER",new String[]{"New booking request","Open the app to accept before the offer expires."}),
            Map.entry("PROVIDER_ACCEPTED",new String[]{"Provider found","Confirm and pay to secure your booking."}),
            Map.entry("BOOKING_CONFIRMED",new String[]{"Booking confirmed","Your booking is confirmed. Open the app for the details."}),
            Map.entry("PROVIDER_EN_ROUTE",new String[]{"Provider on the way","Track your provider live in the app."}),
            Map.entry("PROVIDER_ARRIVED",new String[]{"Provider has arrived","Share your start code to begin the service."}),
            Map.entry("BOOKING_STARTED",new String[]{"Service started","Your booking is now in progress."}),
            Map.entry("COMPLETION_REQUESTED",new String[]{"Confirm completion","Your provider marked the service as complete. Please confirm."}),
            Map.entry("BOOKING_COMPLETED",new String[]{"Booking completed","Thank you. You can rate your provider in the app."}),
            Map.entry("PAYMENT_FAILED",new String[]{"Payment failed","Retry the payment or choose another method before the time runs out."}),
            Map.entry("PAYMENT_DEADLINE_EXTENDED",new String[]{"More time to pay","Your payment window was extended. Open the app to pay."}),
            Map.entry("BOOKING_CANCELLED",new String[]{"Booking cancelled","Your booking was cancelled. Open the app to see the details and any refund to your wallet."}),
            Map.entry("BOOKING_AUTO_CANCELLED",new String[]{"Booking cancelled","Your provider did not start the service in time. The full amount was refunded to your wallet."}),
            Map.entry("PROVIDER_BOOKING_AUTO_CANCELLED",new String[]{"Booking cancelled automatically","You did not start this booking in time, so it was cancelled and the customer was refunded."}),
            Map.entry("BOOKING_UNMATCHED",new String[]{"No provider available","We could not find a provider for your request. Try again or choose another time."}),
            Map.entry("BOOKING_EXPIRED",new String[]{"Booking expired","Your booking request expired. Open the app to book again."}),
            Map.entry("NO_SHOW_REPORTED",new String[]{"Provider could not reach you","Your provider reported that the booking could not start. Open the app to respond."}),
            Map.entry("NO_SHOW_CLAIM_APPROVED",new String[]{"Complaint approved","Your no-show complaint was approved. Your share was added to your wallet."}),
            Map.entry("NO_SHOW_CLAIM_REJECTED",new String[]{"Complaint rejected","Your no-show complaint was rejected. Open the app for the details."}),
            // Chat pushes never include the message text, so nothing private shows on a lock screen.
            Map.entry("CHAT_MESSAGE_FROM_PROVIDER",new String[]{"New message from your provider","Open the app to read it."}),
            Map.entry("CHAT_MESSAGE_FROM_CUSTOMER",new String[]{"New message from your customer","Open the app to read it."}),
            Map.entry("BOOKING_CANCELLED_BY_CUSTOMER",new String[]{"Booking cancelled by customer","The customer cancelled this booking. Your slot is free again."}));
    /** The offer that rings like an incoming call. */
    static final String RINGING="BOOKING_OFFER";
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    com.jobhub.service.engagement.NoticeText texts;
    /** iOS sound for a ringing offer, bundled in the app (iOS plays the default sound when it is missing). */
    static final String RING_SOUND_IOS="booking_ring.caf";
    private final ObjectMapper mapper;
    private final String credentialsPath;
    private final String credentialsJson;
    private final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private JsonNode credentials;
    private String accessToken;
    private Instant tokenExpiry=Instant.EPOCH;
    @Value("${booking.push.enabled:true}") private boolean pushEnabled=true;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.jobhub.repository.engagement.NotificationRepository inbox;
    public BookingPushGateway(ObjectMapper mapper,@Value("${booking.push.service-account-file:}") String path,
                              @Value("${booking.push.service-account-json:}") String json){
        this.mapper=mapper;this.credentialsPath=path==null?"":path.trim();this.credentialsJson=json==null?"":json.trim();
    }
    public boolean enabled(){return pushEnabled&&(!credentialsJson.isEmpty() || !credentialsPath.isEmpty());}
    public boolean send(String deviceToken,BookingDispatchEvent event) throws Exception {
        return sendMessage(message(deviceToken,event,Instant.now()));
    }
    public boolean sendGeneral(String deviceToken,com.jobhub.entity.engagement.Notification notice) throws Exception {
        return sendMessage(generalMessage(deviceToken,notice,Instant.now()));
    }
    private boolean sendMessage(ObjectNode message) throws Exception {
        var credentials=credentials();
        String project=credentials.path("project_id").asText();
        if(!project.matches("[a-z][a-z0-9-]{4,62}")) throw new IllegalStateException("Invalid push project");
        String token=token(credentials);
        var body=mapper.createObjectNode();body.set("message",message);
        var response=client.send(HttpRequest.newBuilder(URI.create("https://fcm.googleapis.com/v1/projects/"+project+"/messages:send"))
                .timeout(Duration.ofSeconds(5)).header("Authorization","Bearer "+token).header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(),HttpResponse.BodyHandlers.ofString());
        if(response.statusCode()==200)return true;
        // Do not log tokens, credentials or response bodies.
        if(response.statusCode()==401){accessToken=null;tokenExpiry=Instant.EPOCH;}
        if(response.statusCode()==404 && response.body().contains("UNREGISTERED"))return false;
        throw new IllegalStateException("Push delivery returned HTTP "+response.statusCode());
    }
    /**
     * Builds the FCM v1 message. Visible events carry a notification the system shows by itself. A ringing offer is
     * different on Android: it is data-only, so the app's background handler runs and shows a full-screen,
     * looping call-style alert until the provider answers, the offer expires or OFFER_CANCELLED arrives. On iOS the
     * same offer is a time-sensitive alert with a ringtone, because a call screen there is reserved for real calls.
     */
    ObjectNode message(String deviceToken,BookingDispatchEvent event,Instant now) {
        var message=mapper.createObjectNode();message.put("token",deviceToken);
        var data=message.putObject("data");
        data.put("eventId",event.getEventId().toString());data.put("requestId",event.getRequestId().toString());
        data.put("type",event.getEventType());
        data.put("serverTime",now.toString());
        var notice=inbox==null?java.util.Optional.<com.jobhub.entity.engagement.Notification>empty():inbox.findByEventId(event.getEventId());
        notice.ifPresent(n -> data.put("notificationId",n.getNotificationId().toString()));
        if(RINGING.equals(event.getEventType()))offerTiming(data,event,notice.map(n -> n.getContextJson()).orElse(null));
        if(event.getOfferId()!=null)data.put("offerId",event.getOfferId().toString());
        if(event.getJobId()!=null)data.put("jobId",event.getJobId().toString());
        if(event.getExpiresAt()!=null)data.put("expiresAt",event.getExpiresAt().toString());
        String[] visible=VISIBLE.get(event.getEventType());
        // Rebuilt from ids (never copied from the stored row) so it matches the inbox without echoing stored text.
        if(visible!=null&&texts!=null&&notice.isPresent())visible=texts.booking(notice.get().getAudience(),event.getEventType(),event.getRequestId(),visible);
        boolean ringing=RINGING.equals(event.getEventType());
        // Text the app shows itself: the ringing screen, and foreground banners for every visible event.
        if(visible!=null){data.put("title",visible[0]);data.put("body",visible[1]);}
        // Revocations and other silent types stay data updates; a ringing offer is drawn by the app on Android.
        if(visible!=null && !ringing) {
            var notification=message.putObject("notification");notification.put("title",visible[0]);notification.put("body",visible[1]);
        }
        long ttl=event.getExpiresAt()==null?300:Math.max(0,Duration.between(now,event.getExpiresAt()).toSeconds());
        var android=message.putObject("android");android.put("priority","HIGH");android.put("ttl",ttl+"s");
        String tag=(event.getEventType()!=null && event.getEventType().startsWith("CHAT_")?"chat-":"booking-")+event.getRequestId();
        android.put("collapse_key",tag);
        if(message.has("notification")){
            var n=android.putObject("notification");n.put("channel_id","booking_updates");n.put("sound","default");n.put("tag",tag);
        }
        boolean alert=visible!=null;
        var apns=message.putObject("apns");var headers=apns.putObject("headers");headers.put("apns-expiration",Long.toString(now.getEpochSecond()+ttl));
        headers.put("apns-push-type",alert?"alert":"background");
        headers.put("apns-priority",alert?"10":"5");
        var aps=apns.putObject("payload").putObject("aps");aps.put("content-available",1);
        if(ringing){
            headers.put("apns-push-type","alert");
            var a=aps.putObject("alert");a.put("title",visible[0]);a.put("body",visible[1]);
            aps.put("sound",RING_SOUND_IOS);
            // Breaks through Focus modes and scheduled summaries when the app has the Time Sensitive capability.
            aps.put("interruption-level","time-sensitive");
            aps.put("thread-id",tag);
        } else if(alert) aps.put("sound","default");
        return message;
    }
    /**
     * Offer timing for the countdown. offeredAt is the event's createdAt, which dispatch sets to the offer's creation
     * time, so it is identical on every retry; serverTime (above) is when this payload was built for this attempt.
     * Catalog ids come from the inbox row written with the event; they are omitted when that row is absent.
     */
    private void offerTiming(ObjectNode data,BookingDispatchEvent event,String contextJson) {
        Instant offeredAt=event.getCreatedAt()==null?null:event.getCreatedAt().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        if(offeredAt!=null)data.put("offeredAt",offeredAt.toString());
        Long window=OfferTiming.responseWindowSeconds(offeredAt,event.getExpiresAt());
        if(window!=null)data.put("responseWindowSeconds",window.toString());
        if(contextJson==null)return;
        try {
            var context=mapper.readTree(contextJson);
            for(String key:List.of("serviceTypeId","optionId","marketId")) {
                var v=context.path(key);
                if(v.isTextual() && v.asText().matches("[0-9]{1,19}"))data.put(key,v.asText());
            }
        } catch(Exception ignored) { /* ids are optional; never block a ringing offer on them */ }
    }
    /** General notifications share the credential/token transport, but never use the ringing booking channel. */
    public ObjectNode generalMessage(String token,com.jobhub.entity.engagement.Notification n,Instant now) {
        var out=mapper.createObjectNode();out.put("token",token);
        String[] text;
        try {text=com.jobhub.service.engagement.GeneralNoticeCatalog.text(n.getNotificationType());}
        catch(IllegalArgumentException e) {text=new String[]{"Account update","An update is available. Open the app for details."};}
        if(texts!=null)try {
            // Same specific text as the inbox, rebuilt from the reference ids rather than copied from the row.
            java.util.Map<String,String> ctx=new java.util.HashMap<>();
            if(n.getContextJson()!=null)mapper.readTree(n.getContextJson()).fields().forEachRemaining(e -> {if(e.getValue().isTextual())ctx.put(e.getKey(),e.getValue().asText());});
            text=texts.general(n.getNotificationType(),n.getReferenceType(),n.getReferenceId(),null,ctx);
        } catch(Exception ignored) { /* keep the catalog text */ }
        var data=out.putObject("data");data.put("notificationId",n.getNotificationId().toString());data.put("type",n.getNotificationType());
        data.put("serverTime",now.toString());data.put("category",com.jobhub.service.engagement.GeneralNoticeCatalog.category(n.getNotificationType()));
        if(n.getReferenceType()!=null)data.put("referenceType",n.getReferenceType());
        if(n.getReferenceId()!=null)data.put("referenceId",n.getReferenceId().toString());
        if(n.getContextJson()!=null)try {
            var context=mapper.readTree(n.getContextJson());
            context.fields().forEachRemaining(e -> {
                if(java.util.Set.of("assignmentId","optionIds","documentId","revisionId","certificateId","educationId","transactionId","ticketId","withdrawalId","status","requirementId","requirementCode","answerVersion","definitionVersion","serviceTypeIds","scope").contains(e.getKey())
                        && e.getValue().isTextual()&&e.getValue().asText().matches("[A-Za-z0-9_\\[\\], -]{1,2048}"))data.put(e.getKey(),e.getValue().asText());
            });
        } catch(Exception e) {throw new IllegalArgumentException("Invalid notification context");}
        var visible=out.putObject("notification");visible.put("title",text[0]);visible.put("body",text[1]);
        var android=out.putObject("android");android.put("priority","NORMAL");android.put("ttl","3600s");
        android.put("collapse_key","notice-"+n.getNotificationId());
        var display=android.putObject("notification");display.put("channel_id","general_updates");display.put("sound","default");display.put("tag","notice-"+n.getNotificationId());
        var apns=out.putObject("apns");var headers=apns.putObject("headers");headers.put("apns-push-type","alert");headers.put("apns-priority","10");
        headers.put("apns-expiration",Long.toString(now.plusSeconds(3600).getEpochSecond()));
        apns.putObject("payload").putObject("aps").put("sound","default");
        return out;
    }
    private synchronized JsonNode credentials() throws Exception {
        if(credentials!=null)return credentials;
        // Prefer the key injected from the secret store; the file path remains for servers that mount a file.
        String raw=!credentialsJson.isEmpty()?credentialsJson:Files.readString(Path.of(credentialsPath));
        JsonNode value;
        try{value=mapper.readTree(raw);}catch(Exception ex){throw new IllegalStateException("Push credentials are not valid JSON");}
        if(value==null || !value.isObject())throw new IllegalStateException("Push credentials are not a JSON object");
        credentials=value;return credentials;
    }
    private synchronized String token(JsonNode credentials) throws Exception {
        if(accessToken!=null && Instant.now().isBefore(tokenExpiry))return accessToken;
        String pem=credentials.path("private_key").asText().replace("-----BEGIN PRIVATE KEY-----","").replace("-----END PRIVATE KEY-----","").replaceAll("\\s","");
        PrivateKey key=KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(pem)));
        Instant now=Instant.now();
        String assertion=Jwts.builder().issuer(credentials.path("client_email").asText())
                .claim("scope","https://www.googleapis.com/auth/firebase.messaging")
                .claim("aud","https://oauth2.googleapis.com/token").issuedAt(Date.from(now)).expiration(Date.from(now.plusSeconds(3600)))
                .signWith(key,Jwts.SIG.RS256).compact();
        String body="grant_type="+URLEncoder.encode("urn:ietf:params:oauth:grant-type:jwt-bearer",StandardCharsets.UTF_8)
                +"&assertion="+URLEncoder.encode(assertion,StandardCharsets.UTF_8);
        var response=client.send(HttpRequest.newBuilder(URI.create("https://oauth2.googleapis.com/token")).timeout(Duration.ofSeconds(5))
                .header("Content-Type","application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
        if(response.statusCode()!=200)throw new IllegalStateException("Push authorization failed");
        var value=mapper.readTree(response.body());accessToken=value.path("access_token").asText();
        if(accessToken.isBlank())throw new IllegalStateException("Push authorization returned no token");
        tokenExpiry=now.plusSeconds(Math.max(0,value.path("expires_in").asLong(3600)-60));return accessToken;
    }
}
