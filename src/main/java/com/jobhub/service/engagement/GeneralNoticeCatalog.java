package com.jobhub.service.engagement;

import java.util.*;

/** Generic lock-screen-safe text. Never include review notes, banking details, message text or evidence values. */
public final class GeneralNoticeCatalog {
    private GeneralNoticeCatalog() {}
    private static final Map<String,String[]> TEXT=Map.ofEntries(
        entry("SERVICE_APPLICATION_SUBMITTED","Application submitted","Your service application was submitted. Open the app for its status."),
        entry("SERVICE_REVIEW_UPDATED","Service review updated","A service review decision is available in the app."),
        entry("DOCUMENT_REVIEW_UPDATED","Document review updated","A document review decision is available in the app."),
        entry("EVIDENCE_REVIEW_UPDATED","Evidence review updated","An evidence revision was reviewed. Open the app for the decision."),
        entry("CERTIFICATE_REVIEW_UPDATED","Certificate review updated","A certificate review decision is available in the app."),
        entry("EDUCATION_REVIEW_UPDATED","Education review updated","An education review decision is available in the app."),
        entry("SKILL_REVIEW_UPDATED","Skill review updated","A skill review decision is available in the app."),
        entry("BANK_ACCOUNT_REVIEW_UPDATED","Bank account review updated","Your bank account verification was updated. Open the app for details."),
        entry("WALLET_UPDATED","Wallet updated","Your wallet activity was updated. Open the app for details."),
        entry("PENALTY_UPDATED","Penalty updated","A penalty record was updated. Open the app for details."),
        entry("WITHDRAWAL_REQUESTED","Withdrawal requested","Your withdrawal request was received. Open the app for its status."),
        entry("WITHDRAWAL_PAID","Withdrawal sent","Your withdrawal status was updated. Open the app for details."),
        entry("WITHDRAWAL_REJECTED","Withdrawal update","Your withdrawal status was updated. Open the app for details."),
        entry("ACCOUNT_RESTRICTION_UPDATED","Account status updated","Your account or service availability was updated. Open the app for details."),
        entry("SUPPORT_TICKET_UPDATED","Support update","Your support request has an update. Open the app to view it."),
        entry("SECURITY_UPDATED","Account security updated","Your account security settings changed. Open the app to review them."),
        entry("CHAT_MESSAGE_FROM_CUSTOMER","New message","Open the app to read your new message."),
        entry("CHAT_MESSAGE_FROM_PROVIDER","New message","Open the app to read your new message."),
        entry("CUSTOMER_DOCUMENT_APPROVED","Document approved","A document you submitted was approved. Open the app for details."),
        entry("CUSTOMER_DOCUMENT_REJECTED","Document needs attention","A document you submitted was reviewed. Open the app to see what to do next."),
        entry("CUSTOMER_DOCUMENT_ACTION_REQUIRED","Document update needed","A document requirement changed. Open the app to update your document."),
        entry("CUSTOMER_DOCUMENT_EXPIRING_SOON","Document expiring soon","A document you submitted expires soon. Open the app to renew it."),
        entry("CUSTOMER_DOCUMENT_EXPIRED","Document expired","A document you submitted has expired. Open the app to renew it."),
        entry("BOOKING_REMINDER_DAY","Booking tomorrow","You have a booking tomorrow. Open the app for the details."),
        entry("BOOKING_STARTING_SOON","Booking starts soon","Your booking starts in about an hour. Open the app for the details."),
        entry("BOOKING_START_WINDOW_OPEN","Booking starts in 30 minutes","Your booking starts soon. Open the app to get ready."),
        entry("BOOKING_NOT_STARTED_WARNING","Booking not started yet","Your booking has not started. Open the app for what happens next."),
        entry("BOOKING_ENDING_SOON","Booking ends soon","Your booking ends in about 15 minutes. Open the app for the details."),
        entry("QA_TEST","Notification test","This is an authorized test notification."));
    private static Map.Entry<String,String[]> entry(String k,String t,String b) { return Map.entry(k,new String[]{t,b}); }
    public static String[] text(String type) {
        var value=TEXT.get(type);if(value==null)throw new IllegalArgumentException("Unknown notification type");return value.clone();
    }
    public static Set<String> types() { return TEXT.keySet(); }
    public static String category(String type) {
        if(type==null)return "GENERAL";
        if(type.startsWith("SERVICE_"))return "SERVICE";
        if(type.startsWith("CUSTOMER_DOCUMENT_")||type.startsWith("DOCUMENT_")||type.startsWith("EVIDENCE_")||type.startsWith("CERTIFICATE_")||type.startsWith("EDUCATION_")||type.startsWith("SKILL_"))return "VERIFICATION";
        if(type.startsWith("WALLET_")||type.startsWith("WITHDRAWAL_")||type.startsWith("BANK_ACCOUNT_")||type.startsWith("PENALTY_"))return "FINANCE";
        if(type.startsWith("SECURITY_")||type.startsWith("ACCOUNT_"))return "ACCOUNT";
        if(type.startsWith("SUPPORT_"))return "SUPPORT";
        if(type.startsWith("CHAT_"))return "CHAT";
        if(type.startsWith("BOOKING_"))return "BOOKING";
        return TEXT.containsKey(type)?"GENERAL":"BOOKING";
    }
}
