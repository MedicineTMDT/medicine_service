
# ==========================================
# STAGE 1: BUILD SPRING BOOT APPLICATION
# ==========================================

FROM maven:3.9.6-eclipse-temurin-21 AS builder

WORKDIR /app

# Copy pom.xml trước để cache dependencies
COPY pom.xml .

RUN mvn dependency:go-offline -B

# Copy source code
COPY src ./src

# Build executable JAR
RUN mvn clean package -DskipTests -B


# ==========================================
# STAGE 2: RUNTIME
# ==========================================

FROM eclipse-temurin:21-jre-alpine

WORKDIR /app

# Copy executable JAR từ build stage
COPY --from=builder /app/target/mono.jar app.jar

# Cấu hình môi trường
ENV SERVER_PORT=8080

# Khai báo port
EXPOSE 8080

# Chạy bằng user không phải root
RUN addgroup -S spring && adduser -S spring -G spring
USER spring

# Start application
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
