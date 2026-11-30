
# ==========================================
# STAGE 1: BUILD
# ==========================================
FROM maven:3.9.6-eclipse-temurin-21 AS builder

WORKDIR /app

# Copy source code
COPY . .

# Build Spring Boot application
RUN mvn clean package -DskipTests

# Kiểm tra vị trí JAR sau khi build
RUN find /app -type f -name "*.jar" -print

# ==========================================
# STAGE 2: RUNTIME
# ==========================================
FROM eclipse-temurin:21-jre-alpine

WORKDIR /app

# Copy executable JAR từ builder
COPY --from=builder /app/mono/target/mono.jar app.jar

EXPOSE 8080

ENTRYPOINT ["java", "-jar", "app.jar"]
