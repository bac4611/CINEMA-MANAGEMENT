# Cấu hình cache

`RedisCacheConfiguration.java` cung cấp bean `movieCatalogStore` cho cache danh
sách phim của `/home` và `/movies`. Giá trị là JSON với kiểu `CatalogSnapshot`
cụ thể; không dùng JPA entity hay Java serialization.

Thiết lập hiện tại:

- TTL mặc định 3 phút; cấu hình bằng `cinema.cache.catalog.ttl`.
- Prefix theo môi trường, có phiên bản payload `v1`.
- Không cache null; có cache danh sách rỗng.
- `cinema.cache.catalog.enabled=false` chuyển sang NoOpCache, không gọi Redis.
- Cache chi tiết phim `MovieInformationCache` hiện vẫn dùng Caffeine.

Thông tin kết nối được khai báo trong `src/main/resources/application*.properties`
và lấy giá trị từ biến môi trường. Không lưu mật khẩu tại đây.

Thiết kế tổng thể: [Redis cache](../../../../../../../../../docs/architecture/redis-cache.md).
