# Cache dữ liệu phim công khai

Đã triển khai Redis cache cho danh sách phim dùng chung ở `/home` và `/movies`:

- `MovieCardSnapshot.java`: dữ liệu bất biến của một thẻ phim, gồm metadata,
  thể loại, tổng điểm và số lượt đánh giá.
- `MovieCatalogCache.java`: nạp theo batch, đọc/ghi cache và xóa sau commit.
  `CatalogSnapshot` là kiểu JSON gốc, bao bọc danh sách snapshot.

Cache hit không truy vấn SQL cho danh sách phim. Cache miss nạp dữ liệu bằng
ba truy vấn cho mỗi danh sách tối đa 1.000 phim; danh sách lớn hơn chia batch
cho thể loại và điểm đánh giá. TTL mặc định 3 phút.

Khi Redis lỗi, đọc từ database. Invalidation lỗi được ghi log và dữ liệu cũ
có thể còn được trả thêm một lần sau TTL. `PublicReadCache` chỉ gom cache miss trong cùng instance;
không cung cấp distributed lock hay đảm bảo nhất quán tuyệt đối giữa các instance.

Kế hoạch mở rộng sau này:

File dự kiến chuyển vào package `com.cinema.management.service.cache.movie`:

- `MovieInformation.java`: dữ liệu công khai, bất biến để lưu cache; không chứa JPA entity.
- `MovieInformationCache.java`: đầu mối đọc cache, nạp dữ liệu từ repository khi cache
  miss và xóa cache sau khi transaction ghi commit thành công.

Hai class chi tiết phim hiện vẫn nằm trong `service/home`. Khi chuyển sang Redis, cập nhật import
của các service sử dụng và di chuyển/cập nhật các bài test liên quan cùng lúc.

Cache danh sách đã bỏ qua cache trong transaction ghi để không phát tán dữ liệu
chưa commit. Cache chi tiết phim hiện vẫn dùng Caffeine, nạp lại ngầm sau 15 phút.

`MovieDetailsWarmUp` mở sẵn trang chi tiết của tối đa 100 phim mới nhất khi web khởi động
và mỗi 5 phút (`cinema.cache.warm-up.interval`), chạy ngầm từng phim một.
Đặt `cinema.cache.warm-up.enabled=false` để tắt.
