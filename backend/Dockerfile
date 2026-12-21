FROM eclipse-temurin:25-jre-noble@sha256:24dd15ea22d69a0e802f9ed1dea120a2778de842c327586c9395e47d57a8f788
WORKDIR /opt/storage
COPY target/storage-0.0.1.jar app.jar
COPY target/classes/app/storage/config/Probe.class app/storage/config/Probe.class
USER 10001:10001
ENTRYPOINT ["java","-jar","app.jar"]
