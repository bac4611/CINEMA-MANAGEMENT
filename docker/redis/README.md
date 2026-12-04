# Hạ tầng Redis

Redis 7.4 Alpine đã được khai báo trực tiếp trong Compose, chưa cần `redis.conf`.
Production không mở cổng Redis ra host; local chỉ bind `127.0.0.1:6379`.
Cache dùng giới hạn bộ nhớ 128 MB, `allkeys-lru`, không lưu AOF/RDB hay volume.

Chạy local:

```powershell
docker compose -f compose.dev.yml up -d --wait
.\mvnw.cmd -pl backend spring-boot:run
```

Backend mặc định dùng `localhost:6379`. Production dùng hostname `redis` qua
mạng Compose. Các biến tùy chỉnh TTL, prefix và bật/tắt cache nằm trong `.env.example`.
Khi dùng Redis bên ngoài, cần điều chỉnh Compose/kết nối và xác thực tương ứng.

Redis lưu cache có thể nạp lại. SQL Server tiếp tục là nguồn dữ liệu gốc.
