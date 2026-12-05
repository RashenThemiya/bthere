FROM maven:3.9.11-eclipse-temurin-17 AS build

WORKDIR /app

COPY pom.xml ./
RUN mvn -B dependency:go-offline

COPY src ./src
RUN mvn -B clean package -DskipTests

FROM eclipse-temurin:17-jre-alpine

WORKDIR /app

RUN apk upgrade --no-cache && addgroup -S spring && adduser -S spring -G spring

# Add the AWS Mumbai RDS root certificates to the existing Java trust store;
# keep the standard roots needed by outbound HTTPS services.
COPY src/main/resources/certs/rds-ap-south-1-bundle.pem /tmp/rds-ap-south-1-bundle.pem
RUN echo 'ca4a9dc14e06c3f84274eff3ffed0e5d4d3463141593e1159eb4a0904df6cd74  /tmp/rds-ap-south-1-bundle.pem' | sha256sum -c - \
    && awk '/BEGIN CERTIFICATE/ { n++ } { print > ("/tmp/rds-ca-" n ".pem") } END { if (n != 3) exit 1 }' /tmp/rds-ap-south-1-bundle.pem \
    && for n in 1 2 3; do keytool -importcert -noprompt -trustcacerts -cacerts -storepass changeit -alias "bthere-rds-ca-$n" -file "/tmp/rds-ca-$n.pem" || exit 1; done \
    && rm /tmp/rds-ap-south-1-bundle.pem /tmp/rds-ca-*.pem

COPY --from=build --chown=spring:spring /app/target/jobhub-0.0.1-SNAPSHOT.jar app.jar

USER spring:spring

EXPOSE 8080

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
