# Cache đánh giá công khai theo phim và trang

## Hành vi

- `/movies/details/{id}` và `/movies/details?id=...` dùng chung cache đánh giá.
- Query `reviewPage` mặc định 1, mỗi trang 10 đánh giá, có liên kết trang trước/sau.
- Chỉ lấy đánh giá gốc, trạng thái `Visible`, có rating (bao gồm điểm 0).
- Sắp xếp `createdAt DESC, reviewId DESC` để thứ tự ổn định khi trùng timestamp.
- Điểm trung bình và tổng lượt đánh giá tính trên toàn bộ đánh giá công khai của
  phim, không tính riêng trang đang xem. Điểm trung bình làm tròn HALF_UP 2 chữ số.
- Trang âm/0 chuyển thành trang 1; trang vượt giới hạn chuyển thành trang cuối.
  Key được chuẩn hóa trước khi ghi Redis để không tạo key vô hạn từ tham số URL.

## Cấu trúc

```text
repository/movie/projection/PublicReviewData.java   # Chỉ các trường được hiển thị công khai
service/cache/movie/MovieReviewCache.java           # Summary, page, invalidation theo phim
config/cache/RedisCacheConfiguration.java           # movieReviewCacheManager, TTL, typed JSON
```

Repository đọc scalar projection và phân trang tại DB bằng Pageable; không nạp
JPA entity `Review` hoặc toàn bộ tài khoản của người đánh giá. JSON snapshot chỉ
chứa review ID, nội dung, điểm, thời gian và tên hiển thị, cùng tổng điểm/số lượng.
Không chứa email, user ID, password, session, trạng thái tài khoản hay CSRF.
Mỗi request tạo ViewModel mới từ record/list bất biến.

Các key production ví dụ:

```text
cinema:production:v1:movie-reviews:42::summary
cinema:production:v1:movie-reviews:42::page:10:1
cinema:production:v1:movie-reviews:42::page:10:2
```

Cache manager tạo namespace riêng theo ID phim đã tìm thấy. Summary được dùng
chung giữa các trang, xác định tổng số trang trước khi đọc cache page.
Mỗi payload/trang và summary có TTL mặc định 60 giây; cache cả summary rỗng.

## Invalidation và giới hạn

`DefaultHomeService.addReview()` lưu thành công sẽ đăng ký xóa cache danh sách phim
và toàn bộ namespace đánh giá của phim đó sau commit. Xóa theo SCAN và prefix riêng
của phim, không FLUSHDB và không xóa đánh giá của phim khác. Sau redirect về trang 1,
đánh giá vừa gửi cùng tổng điểm mới sẽ được nạp lại.

Rollback hoặc đánh giá bị từ chối không xóa cache. Transaction ghi bỏ qua cache
chung để không đọc dữ liệu cũ hay phát tán dữ liệu chưa commit. Redis lỗi thì đọc DB;
lỗi invalidation sau commit được log, dữ liệu cũ có thể tồn tại đến hết TTL.
Các lượt đọc và ghi đồng thời giữa nhiều instance vẫn có thể tạo snapshot cũ đến
hết TTL; chưa có distributed locking/version fencing. Summary và page không được
đọc trong một thao tác Redis nguyên tử.

Hiện app chưa có chức năng sửa/ẩn/xóa đánh giá. Khi thêm chức năng đó, gọi
`MovieReviewCache.evictAfterCommit(movieId)` và xóa `MovieCatalogCache` sau cập nhật.
Thay đổi trực tiếp trong DB cần xóa cache hoặc chờ TTL. Tên hiển thị thay đổi có thể
chậm tối đa TTL trước khi xuất hiện trong đánh giá đã cache.

HTML vẫn render mỗi request. Trạng thái tài khoản và quyền gửi đánh giá được đọc
mới; form/CSRF không thuộc cache. Movie metadata vẫn dùng Caffeine, lịch dùng Redis.

## Cấu hình và kiểm thử

```properties
CINEMA_CACHE_REVIEWS_ENABLED=true
CINEMA_CACHE_REVIEWS_TTL=60s
```

Tắt flag sẽ dùng NoOpCacheManager, giữ phân trang và đọc DB trực tiếp. Khi chưa cache,
phim có đánh giá cần 2 truy vấn: tổng điểm/số lượng và tối đa 10 review rows. Không có
đánh giá thì chỉ cần truy vấn tổng hợp. Đây là đánh đổi để không tải toàn bộ review.

```powershell
docker compose -f compose.dev.yml up -d --wait
$env:REDIS_TEST_PORT = '6379'
.\mvnw.cmd -pl backend -am verify
```

Các test thường tắt Redis reviews. Integration test dùng Redis thật trong namespace
`cinema:review-test:v1:` dành riêng cho test. Kiểm tra lọc/ordering, phân trang HTML,
summary toàn phim, normalization, immutable snapshot, JSON/TTL, invalidation mọi trang
của đúng phim, rollback, fallback DB, account/CSRF và phim không tồn tại.

Với fixture kiểm thử, trang chi tiết có reviews dùng 6 SQL khi toàn bộ cache lạnh.
Khi metadata, lịch và review page đã warm, request ẩn danh không phát sinh SQL.
Trang review chưa cache cần thêm 1 SQL khi summary đã warm. Request đăng nhập vẫn
đọc trạng thái tài khoản riêng; đây không phải phép đo độ trễ production.
