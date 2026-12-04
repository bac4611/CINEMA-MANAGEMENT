# Redis cache layout ghế và lịch chiếu

## Phạm vi

| Cache | Dữ liệu | Key sau prefix môi trường | TTL mặc định |
| --- | --- | --- | --- |
| `seat-layout` | ID/mã/loại ghế và hệ số giá, không có trạng thái đặt chỗ | `seat-layout::{roomId}` | 15 phút |
| `booking-schedule` | Scalar rows lịch chiếu và thông tin phim hiển thị | `booking-schedule::{movieId hoặc all}:{from}:{until}` | 60 giây |
| `movie-schedule` | Scalar rows lịch chiếu trên trang chi tiết phim | `movie-schedule::{movieId}:{from}:{until}` | 60 giây |

Prefix mặc định local là `cinema:local:v1:`, production là `cinema:production:v1:`.
Không cache HTML, tài khoản, session, CSRF, trạng thái thanh toán, số ghế đã bán
hay số ghế đang giữ.

## Cấu trúc và luồng đọc

```text
service/cache/
├── PublicReadCache.java          # Read-through, SQL fallback, invalidation sau commit
└── theater/
    ├── SeatLayoutCache.java      # LayoutSnapshot chứa SeatLayoutData
    └── ShowtimeCache.java        # BookingSnapshot và MovieSnapshot
```

- `DefaultBookingService.getSchedule()` lấy rows lịch qua `ShowtimeCache`.
  Thể loại, tổng ghế phòng, số ghế đã bán và số ghế đang giữ vẫn truy vấn mới.
- `DefaultBookingService.buildBookingView()` lấy layout qua `SeatLayoutCache`.
  Ghế đang bị người khác giữ/đã bán và ghế của phiên hiện tại vẫn lấy từ database.
- `DefaultHomeService` lấy lịch chiếu qua `ShowtimeCache` khi dựng trang chi tiết.
  Metadata phim vẫn dùng Caffeine; [đánh giá được cache theo trang](movie-review-cache.md).

Các payload là record/list bất biến, serialize JSON với kiểu gốc cụ thể để giữ
`LocalDate`, `LocalDateTime`, `BigDecimal`; không lưu JPA entity hay ViewModel.

Cache `/booking` không chứa timestamp chính xác của request trong key. Mỗi lần đọc
sẽ lọc lại các suất có `startTime < now`, kể cả cache hit. Phim được lọc theo ID
vẫn giữ tiêu đề khi suất cuối cùng vừa qua giờ; phim không tồn tại vẫn trả 404.
Key chứa khoảng ngày nên dữ liệu không bị lẫn khi chuyển sang ngày mới.

## Invalidation và tính nhất quán

- `DefaultStaffService.saveSchedule()` thành công: xóa toàn bộ `booking-schedule`
  và `movie-schedule` sau commit, bao gồm mọi filter và khoảng ngày.
- Thêm/sửa/xóa phim thành công: xóa hai cache lịch vì snapshot lịch `/booking`
  còn chứa tiêu đề, poster, thời lượng, phân loại tuổi và ngôn ngữ của phim.
- Rollback hoặc thay đổi bị từ chối không xóa cache.
- Trong transaction ghi, bỏ qua cache chung để tránh đọc cũ hoặc phát tán dữ liệu
  chưa commit. Kiểm tra/khóa ghế, giữ ghế, giá khi chọn ghế và thanh toán vẫn dùng DB.
- Dự án hiện không có luồng ứng dụng sửa layout/bảng hệ số giá. Khi thêm luồng đó,
  gọi `SeatLayoutCache.evictAfterCommit(roomId)` sau sửa ghế trong phòng;
  gọi `evictAllAfterCommit()` sau sửa hệ số giá chung. Thay đổi trực tiếp trong SQL
  cần xóa cache liên quan hoặc chờ TTL; không có cơ chế tự phát hiện thay đổi ngoài app.

Các lệnh Redis ghi/xóa chạy đồng bộ, clear dùng SCAN theo prefix của từng cache.
Redis lỗi sẽ ghi log và trả dữ liệu DB. Invalidation lỗi sau commit không làm
thất bại thao tác DB đã thành công; dữ liệu cache cũ có thể còn đến hết TTL.
Khóa Java chỉ gom cache miss trong một instance. Chưa có distributed lock/version
fencing; các lần đọc và cập nhật đồng thời giữa nhiều instance có thể giữ cache cũ
đến hết TTL.

## Cấu hình

```properties
CINEMA_CACHE_SEAT_LAYOUT_ENABLED=true
CINEMA_CACHE_SEAT_LAYOUT_TTL=15m
CINEMA_CACHE_SCHEDULE_ENABLED=true
CINEMA_CACHE_SCHEDULE_TTL=60s
```

Các biến có trong `.env.example`. Dùng chung Redis và prefix với cache danh sách phim.
Không cần thay đổi Compose. Có thể tắt riêng từng nhóm cache để luôn đọc DB.

## Kiểm thử

```powershell
docker compose -f compose.dev.yml up -d --wait
$env:REDIS_TEST_PORT = '6379'
.\mvnw.cmd -pl backend -am verify
```

Test thường dùng NoOpCache, giữ các kiểm tra SQL/locking hiện có. CI và lệnh trên
chạy thêm `TheaterRedisIntegrationTests` với Redis thật, namespace
`cinema:theater-test:v1:` dành riêng cho test; không dùng FLUSHDB.

Đã kiểm tra cache hit/miss, JSON/TTL, key theo ngày/phim/phòng, lọc suất đã qua giờ,
commit/rollback, sửa lịch và metadata phim, xóa phim, invalidation layout/bảng giá,
Redis lỗi và việc ghế giữ/hết hạn vẫn cập nhật khi layout/lịch đã warm.

Với fixture integration test, số SQL ở request đọc lặp lại:

| Luồng đọc | Cache lạnh | Cache nóng |
| --- | --- | --- |
| Lịch `/booking` có dữ liệu | 5 | 4 |
| Trang chọn ghế | 3 | 2 |
| Trang chi tiết, toàn bộ cache nội dung đã warm | — | 0 |

Đây là số truy vấn của fixture kiểm thử, không phải phép đo độ trễ production.
Trang chi tiết ở bảng trên tính cả cache đánh giá mới. Các test riêng của cache
lịch vẫn tắt cache đánh giá để kiểm tra độc lập, khi đó còn truy vấn review summary.
