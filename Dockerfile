FROM eclipse-temurin:21-jdk

WORKDIR /app

COPY backend/src ./src
COPY frontend/web ./frontend/web
COPY data ./data

RUN mkdir -p out && javac -encoding UTF-8 -d out src/com/kavach/*.java

EXPOSE 8080

CMD ["sh", "-c", "java -cp out com.kavach.Main ${PORT:-8080}"]