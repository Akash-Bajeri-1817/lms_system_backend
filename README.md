# LMS Platform

Production-grade Learning Management System built with
Spring Boot 3, PostgreSQL, Elasticsearch, and AWS S3.

## Features
- JWT authentication with role-based access control
- Course management with video lessons (HLS streaming)
- Razorpay payment integration
- Elasticsearch powered search
- Auto-grading quiz engine
- Progress tracking + PDF certificates with QR codes
- Email notifications for all key events
- Video piracy protection with user-bound tokens

## Tech Stack
Java 21, Spring Boot 3.x, PostgreSQL, Elasticsearch,
Apache Kafka, AWS S3, FFmpeg, Docker, Razorpay

## Run locally
docker-compose up -d
./mvnw spring-boot:run

## API Documentation
http://localhost:8080/swagger-ui/index.html