FROM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /app
COPY apps/api/gradle/ gradle/
COPY apps/api/gradlew apps/api/settings.gradle apps/api/build.gradle apps/api/gradle.properties ./
RUN sed -i 's/\r$//' gradlew && chmod +x gradlew
RUN sed -i '/org.gradle.java.home/d' gradle.properties
COPY apps/api/carabo-bom/ carabo-bom/
COPY apps/api/carabo-domain/ carabo-domain/
COPY apps/api/carabo-core/ carabo-core/
COPY apps/api/carabo-signer/ carabo-signer/
COPY apps/api/carabo-ose-client/ carabo-ose-client/
COPY apps/api/carabo-sunat-client/ carabo-sunat-client/
COPY apps/api/carabo-storage/ carabo-storage/
COPY apps/api/carabo-scheduler/ carabo-scheduler/
COPY apps/api/carabo-starter-quarkus/ carabo-starter-quarkus/
COPY migrations/ /migrations/
RUN mkdir -p /app/migrations \
    && cp /migrations/001-document-schema.sql /app/migrations/V1__document_schema.sql \
    && cp /migrations/003-gre-and-apikey.sql /app/migrations/V2__gre_and_api_key.sql \
    && cp /migrations/004-correlatives-and-idempotency.sql /app/migrations/V3__correlatives_and_idempotency.sql \
    && cp /migrations/005-api-key-hardening.sql /app/migrations/V4__api_key_hardening.sql \
    && cp /migrations/006-signing-and-note-metadata.sql /app/migrations/V5__signing_and_note_metadata.sql \
    && cp /migrations/007-utc-timestamps.sql /app/migrations/V6__utc_timestamps.sql \
    && cp /migrations/008-operational-reliability.sql /app/migrations/V7__operational_reliability.sql \
    && cp /migrations/009-async-operations.sql /app/migrations/V8__async_operations.sql \
    && cp /migrations/010-producer-integrations.sql /app/migrations/V9__producer_integrations.sql \
    && cp /migrations/011-deferred-fiscal-issuance.sql /app/migrations/V10__deferred_fiscal_issuance.sql \
    && cp /migrations/012-fiscal-corrections.sql /app/migrations/V11__fiscal_corrections.sql \
    && cp /migrations/013-fiscal-response-codes.sql /app/migrations/V12__fiscal_response_codes.sql \
    && cp /migrations/014-deferred-dispatch-guides.sql /app/migrations/V13__deferred_dispatch_guides.sql \
    && cp /migrations/015-managed-tenant-credentials.sql /app/migrations/V14__managed_tenant_credentials.sql \
    && cp /migrations/016-customer-document-mail.sql /app/migrations/V15__customer_document_mail.sql \
    && cp /migrations/017-fiscal-routing.sql /app/migrations/V16__fiscal_routing.sql \
    && cp /migrations/018-original-credit-precision.sql /app/migrations/V17__original_credit_precision.sql \
    && cp /migrations/019-external-document-archive.sql /app/migrations/V18__external_document_archive.sql \
    && cp /migrations/020-document-ingestion-batches.sql /app/migrations/V19__document_ingestion_batches.sql \
    && cp /migrations/021-capture-profile.sql /app/migrations/V20__capture_profile.sql \
    && cp /migrations/022-operation-type.sql /app/migrations/V21__operation_type.sql \
    && cp /migrations/023-fiscal-reconciliation.sql /app/migrations/V22__fiscal_reconciliation.sql \
    && test -s /app/migrations/V22__fiscal_reconciliation.sql \
    && test -s /app/migrations/V21__operation_type.sql \
    && test -s /app/migrations/V20__capture_profile.sql \
    && test -s /app/migrations/V19__document_ingestion_batches.sql \
    && test -s /app/migrations/V18__external_document_archive.sql \
    && test -s /app/migrations/V17__original_credit_precision.sql \
    && test -s /app/migrations/V16__fiscal_routing.sql \
    && test -s /app/migrations/V1__document_schema.sql \
    && test -s /app/migrations/V2__gre_and_api_key.sql \
    && test -s /app/migrations/V3__correlatives_and_idempotency.sql \
    && test -s /app/migrations/V4__api_key_hardening.sql \
    && test -s /app/migrations/V5__signing_and_note_metadata.sql \
    && test -s /app/migrations/V6__utc_timestamps.sql \
    && test -s /app/migrations/V7__operational_reliability.sql \
    && test -s /app/migrations/V8__async_operations.sql \
    && test -s /app/migrations/V9__producer_integrations.sql
RUN ./gradlew :carabo-starter-quarkus:quarkusBuild --no-daemon

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
ARG CARABO_API_VERSION=0.2.0
ARG CARABO_BUILD_DATE=unknown
ARG CARABO_COMMIT=unknown
COPY --from=build /app/carabo-starter-quarkus/build/quarkus-app/ ./
COPY --from=build /app/migrations/ /app/migrations/
ENV FLYWAY_LOCATIONS=filesystem:/app/migrations
ENV CARABO_VERSION=$CARABO_API_VERSION \
    CARABO_BUILD_DATE=$CARABO_BUILD_DATE \
    CARABO_COMMIT=$CARABO_COMMIT
EXPOSE 8998
ENTRYPOINT ["java", "-jar", "quarkus-run.jar"]
