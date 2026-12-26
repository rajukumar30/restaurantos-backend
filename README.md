# Orvilo Backend

Spring Boot modular monolith for the Orvilo multi-tenant restaurant platform.

## Stack
- Java 21
- Spring Boot
- Spring Security
- PostgreSQL
- Flyway
- Maven

## Development

`JWT_SECRET` is required; the application refuses to start without a private value of at least 32 bytes.

```bash
export JWT_SECRET="$(openssl rand -base64 48)"
mvn spring-boot:run
```

See `docs/` for product and engineering documentation.