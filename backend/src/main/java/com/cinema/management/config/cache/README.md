# Cấu hình cache

`RedisCacheConfiguration.java` cung cấp bean `movieCatalogStore` cho cache danh
sách phim của `/home` và `/movies`. Giá trị là JSON với kiểu `CatalogSnapshot`
cụ thể; không dùng JPA entity hay Java serialization.

Các bean bổ sung:

- `seatLayoutStore`: layout phòng và hệ số giá, TTL mặc định 15 phút.
- `bookingScheduleStore`: lịch hiển thị trang `/booking`, TTL mặc định 60 giây.
- `bookingDetailsStore`: thể loại phim và số ghế mỗi phòng trên trang `/booking`, TTL mặc định 60 giây.
- `movieScheduleStore`: lịch hiển thị trang chi tiết phim, TTL mặc định 60 giây.
- `movieReviewCacheManager`: namespace riêng theo phim cho summary và từng trang
  đánh giá công khai, TTL mặc định 60 giây.
- `chatbotMoviesStore`: metadata phim/thể loại phục vụ gợi ý, TTL mặc định 5 phút.
- `chatbotShowtimesStore`: timeline lịch chiếu phục vụ gợi ý, TTL mặc định 60 giây.

Hết TTL, giá trị cũ vẫn được trả ngay trong tối đa `cinema.cache.stale-for`
(mặc định 30 phút) trong lúc một luồng nền nạp giá trị mới, nên Redis giữ key trong
TTL + stale-for. Đặt `0s` để tắt. Thay đổi lưu qua ứng dụng vẫn xóa cache ngay sau commit.

Giá trị từng cache có kiểu snapshot JSON cụ thể. Redis ghi/xóa đồng bộ;
xóa nhiều key dùng SCAN theo prefix của cache, không dùng FLUSHDB.
Chi tiết: [cache layout và lịch chiếu](../../../../../../../../../docs/architecture/theater-cache.md).

Thiết lập hiện tại:

- TTL mặc định 3 phút; cấu hình bằng `cinema.cache.catalog.ttl`.
- Prefix theo môi trường, có phiên bản payload `v1`.
- Không cache null; có cache danh sách rỗng.
- `cinema.cache.catalog.enabled=false` chuyển sang NoOpCache, không gọi Redis.
- Cache chi tiết phim `MovieInformationCache` hiện vẫn dùng Caffeine: nạp lại ngầm sau 15 phút, bỏ sau 45 phút.

Thông tin kết nối được khai báo trong `src/main/resources/application*.properties`
và lấy giá trị từ biến môi trường. Không lưu mật khẩu tại đây.

Thiết kế tổng thể: [Redis cache](../../../../../../../../../docs/architecture/redis-cache.md).
