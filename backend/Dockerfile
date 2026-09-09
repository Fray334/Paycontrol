# --- Etapa de compilacion -------------------------------------------------------------
FROM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /build

# Las dependencias se resuelven en una capa aparte para que un cambio en el codigo no
# obligue a descargarlas de nuevo en cada construccion.
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN chmod +x mvnw && ./mvnw -B dependency:go-offline

COPY src/ src/
RUN ./mvnw -B -DskipTests package

# --- Etapa de ejecucion ---------------------------------------------------------------
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

# Usuario sin privilegios: si alguien lograse ejecutar codigo dentro del contenedor, no
# lo hara como root.
RUN addgroup -S paycontrol && adduser -S paycontrol -G paycontrol

COPY --from=build /build/target/paycontrol-backend-*.jar app.jar
RUN chown -R paycontrol:paycontrol /app

USER paycontrol
EXPOSE 8080

# MaxRAMPercentage deja que la JVM se ajuste al limite de memoria del contenedor en lugar
# de asumir la RAM del anfitrion.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
