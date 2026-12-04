# Redis cache danh sách phim

## Trạng thái

Đã triển khai Redis cache danh sách phim dùng chung cho `/home` và `/movies`.
`MovieCatalogCache` nạp metadata, thể loại và tổng điểm đánh giá vào snapshot bất biến;
`DefaultHomeService` tạo ViewModel mới mỗi lần đọc, sau đó mới phân loại theo ngày
và chọn ngẫu nhiên phim nổi bật. Không cache HTML, dữ liệu tài khoản hay CSRF.

TTL mặc định 3 phút. Thêm/sửa/xóa phim và thêm đánh giá thành công sẽ xóa toàn bộ
key danh sách sau commit. Rollback giữ cache cũ; transaction ghi bỏ qua cache chung.
Cache chi tiết phim `service/home/MovieInformationCache.java` vẫn dùng Caffeine.

Đã bổ sung [Redis cache layout ghế và lịch chiếu](theater-cache.md) cho `/booking`,
trang chọn ghế và phần lịch chiếu trên trang chi tiết phim. Metadata chi tiết phim
tiếp tục dùng Caffeine; [đánh giá công khai được cache theo trang](movie-review-cache.md),
trạng thái ghế vẫn đọc mới từ SQL Server.

## Chạy và kiểm thử

```powershell
docker compose -f compose.dev.yml up -d --wait
.\mvnw.cmd -pl backend spring-boot:run
```

Các biến cấu hình: `CINEMA_CACHE_CATALOG_ENABLED` (mặc định true),
`CINEMA_CACHE_CATALOG_TTL` (3m), `CINEMA_CACHE_REDIS_PREFIX`, `REDIS_HOST`,
`REDIS_PORT`, `REDIS_PASSWORD`. Prefix local là `cinema:local:v1:`, production là
`cinema:production:v1:`; key đầy đủ kết thúc bằng `movie-catalog::all`.

Kiểm thử mặc định dùng NoOpCache để các test SQL/HTTP cũ không cần Redis.
Để chạy cả integration test Redis thực tế:

```powershell
$env:REDIS_TEST_PORT = '6379'
.\mvnw.cmd -pl backend -am verify
```

Integration test dùng namespace `cinema:integration-test:v1:`, không dùng `FLUSHDB`.
Chạy trên Redis dành riêng cho kiểm thử. CI đã có Redis service và bật test này.

Production Compose thêm Redis không mở host port, giới hạn bộ nhớ và healthcheck.
Script deploy khởi động cả dependency Redis trước ứng dụng. Đưa thay đổi lên
production thông qua quy trình build, publish image và deploy của repository.

## Khi Redis lỗi

Đọc/ghi Redis có timeout 300 ms; lỗi cache sẽ đọc từ SQL Server và ghi log.
Redis không tham gia application readiness. Invalidation lỗi sau commit không
đảo ngược giao dịch đã thành công; cache cũ có thể tồn tại đến hết TTL.
Các instance dùng chung Redis nhưng khóa gom cache miss chỉ có hiệu lực trong
một instance; đọc và cập nhật đồng thời vẫn có thể tạo cache cũ đến hết TTL.
Chưa triển khai distributed lock hoặc version fencing.

## Cấu trúc đích (bao gồm kế hoạch mở rộng)

```text
CINEMA-MANAGEMENT/
├── backend/
│   ├── pom.xml                                      # Đã thêm Redis starter
│   └── src/
│       ├── main/
│       │   ├── java/com/cinema/management/
│       │   │   ├── config/cache/                    # Đã dựng thư mục
│       │   │   │   └── RedisCacheConfiguration.java # Đã triển khai
│       │   │   ├── service/cache/movie/             # Đã dựng thư mục
│       │   │   │   ├── MovieCatalogCache.java       # Đã triển khai
│       │   │   │   ├── MovieCardSnapshot.java       # Đã triển khai
│       │   │   │   ├── MovieInformation.java        # Sẽ chuyển từ service/home
│       │   │   │   └── MovieInformationCache.java   # Sẽ chuyển và dùng Redis
│       │   │   ├── service/home/
│       │   │   ├── service/staff/
│       │   │   ├── service/booking/
│       │   │   ├── controller/
│       │   │   ├── repository/
│       │   │   └── model/
│       │   └── resources/
│       │       └── application*.properties         # Đã thêm cấu hình Redis
│       └── test/java/com/cinema/management/
│           └── service/cache/movie/                 # Unit test và Redis integration test
├── docker/redis/                                    # Đã dựng thư mục
├── docs/architecture/redis-cache.md                  # Tài liệu này
├── compose.dev.yml                                  # Redis local
├── compose.prod.yml                                 # Backend và Redis
└── .env.example                                     # Biến Redis/cache
```

Hai file `MovieInformation*` chưa chuyển package hay chuyển sang Redis.
Các mục mở rộng bên dưới là thiết kế ban đầu để tham khảo, chưa thuộc phạm vi
cache danh sách phim đã triển khai.

## Ranh giới trách nhiệm

| Thành phần | Trách nhiệm |
| --- | --- |
| `config/cache` | Cấu hình kết nối qua Spring, cache manager, JSON serializer, TTL và prefix |
| `service/cache/movie` | Đọc/ghi cache phim, nạp qua repository, invalidation sau commit |
| Service nghiệp vụ | Gọi đầu mối cache; yêu cầu xóa cache khi thay đổi dữ liệu liên quan |
| Repository | Truy cập SQL Server bằng JPA như hiện tại |
| `docker/redis` và Compose | Cấu hình hạ tầng Redis |

Không thêm Redis repository cho JPA entity. Không cần service ứng dụng riêng
hay thay đổi frontend để sử dụng cache phía backend.

## Luồng cache chi tiết phim dự kiến (chưa chuyển sang Redis)

```text
Controller → Service → MovieInformationCache → Redis
                                │              │
                                │         hit: trả dữ liệu
                                │
                                └── miss → Repository → SQL Server
                                              │
                                       lưu Redis với TTL
                                              │
                                         trả dữ liệu

Sửa phim → SQL Server commit → xóa cache phim → lần đọc sau nạp lại
```

## Kế hoạch riêng: chuyển cache metadata sang Redis (chưa triển khai)

- Chuyển cache metadata phim từ Caffeine sang Redis với TTL ban đầu 15 phút.
- Dùng `MovieInformation` làm payload JSON và kiểm tra round-trip của Java record,
  bao gồm trường `LocalDate`.
- Dùng prefix phân biệt ứng dụng, môi trường và phiên bản payload, ví dụ
  `cinema:production:v1:movie-information::123`.
- Giữ `get(movieId)` và `evictAfterCommit(movieId)` làm đầu mối cho các service.
- Giữ việc bỏ qua cache trong transaction ghi và không cache dữ liệu chưa commit.
- Không cache kết quả null trong giai đoạn đầu, tương đương hành vi hiện tại.
- Thiết kế timeout và phương án đọc từ SQL Server khi Redis không khả dụng;
  xử lý riêng lỗi invalidation để tránh coi cache cũ là đã được xóa thành công.
- Xác minh hành vi khi nhiều request cùng cache miss; cơ chế tải nguyên tử theo key
  hiện tại của Caffeine không tự động được bảo toàn khi đổi sang Redis.
- Kiểm tra thứ tự đọc/ghi đồng thời với invalidation; xóa sau commit và TTL
  không đảm bảo tuyệt đối rằng cache luôn phản ánh dữ liệu mới nhất.

Danh sách phim và danh mục có thể bổ sung sau khi cache metadata hoạt động ổn định.
Giữ ghế, xác nhận ghế trống, booking và thanh toán nằm ngoài phạm vi thay đổi này.

## Kiểm tra khi chuyển cache metadata sang Redis

- Cache miss nạp SQL Server và cache hit trả đúng payload mà không truy vấn lại.
- JSON đọc lại đúng kiểu, TTL và prefix đúng cấu hình.
- Commit cập nhật phim xóa cache; rollback không phát tán dữ liệu chưa commit.
- Redis không khả dụng không làm hỏng luồng đọc có thể phục vụ từ database.
- Cập nhật các test Caffeine liên quan theo triển khai Redis mới.
