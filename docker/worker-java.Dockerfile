FROM gradle:9-jdk21 AS build
WORKDIR /app
COPY workflows/java/ .
RUN gradle installDist --no-daemon

# make test: the Workflow, Activity and Bug in Workflow Worker tests.
FROM build AS test
RUN gradle test --no-daemon

FROM eclipse-temurin:21-jre
COPY --from=build /app/build/install/worker /app
CMD ["/app/bin/worker"]
