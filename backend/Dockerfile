FROM maven:3.10.2-eclipse-temurin-25-noble

WORKDIR /app

COPY pom.xml .
COPY src ./src

RUN mvn -B -DskipTests package

ENV PORT=10000

EXPOSE 10000

CMD ["mvn", "-B", "exec:java"]
