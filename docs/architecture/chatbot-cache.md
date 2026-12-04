# Redis cache dữ liệu phim cho chatbot

## Phạm vi

`POST /api/chatbot/recommend` dùng hai cache nguồn dữ liệu công khai:

| Cache | Payload | TTL mặc định |
| --- | --- | --- |
| `chatbot-movies::all` | ID, tiêu đề, phân loại tuổi, thời lượng, synopsis, danh sách thể loại | 5 phút |
| `chatbot-showtimes::all` | Movie ID và startTime của lịch chiếu | 60 giây |

Prefix theo môi trường dùng chung cấu hình Redis hiện có, ví dụ:

```text
cinema:production:v1:chatbot-movies::all
cinema:production:v1:chatbot-showtimes::all
```

Cache không chứa mood, companion, intensity, tài khoản, session, dự đoán thể loại,
điểm gợi ý hay câu trả lời. Các bước dự đoán/chấm điểm/sắp xếp/top 5 vẫn chạy mỗi
request dựa trên input hiện tại và cùng một mốc thời gian của request.

## Cấu trúc và truy vấn

```text
repository/movie/projection/ChatbotMovieData.java
repository/theater/projection/ChatbotShowtimeData.java
service/cache/chatbot/ChatbotDataCache.java
service/chatbot/DefaultChatbotService.java
```

`ChatbotDataCache` dùng `PublicReadCache` và snapshot record/list bất biến, JSON có
kiểu gốc cụ thể. Repository trả scalar projection; không serialize JPA entity.

Khi cache lạnh và có tối đa 1.000 phim, chatbot dùng 3 SQL: metadata phim, thể loại
theo batch ID, timeline lịch chiếu. Mỗi 1.000 ID tiếp theo thêm một query thể loại
để tránh giới hạn tham số SQL Server. Không truy vấn lazy lịch riêng cho từng phim.
Khi cả hai cache nóng, không phát sinh SQL cho dữ liệu chatbot. Dataset rỗng chỉ cần
1 SQL metadata và được cache; không chạy query thể loại với IN rỗng hoặc query lịch.

Lịch được tách khỏi metadata để có TTL ngắn hơn. `nextShowtime` được tính lại từ
thời gian request trên timeline đã cache, không lưu dưới dạng kết quả gợi ý.
Giữ hành vi nghiệp vụ cũ: showtimeCount tính mọi startTime không null; nếu không còn
suất tương lai thì dùng thời điểm đầu tiên của danh sách làm fallback. Do đó snapshot
timeline hiện gồm cả lịch sử; chưa thay đổi cách đếm hoặc lọc lịch theo nghiệp vụ.

## Invalidation và lỗi

- Thêm/sửa/xóa phim thành công: xóa cả metadata và timeline chatbot sau commit.
- Lưu lịch chiếu thành công: chỉ xóa timeline chatbot, giữ metadata phim nóng.
- Rollback và thay đổi bị từ chối giữ cache hiện có. Transaction ghi bỏ qua cache
  chung để không phát tán dữ liệu chưa commit.
- Redis lỗi thì đọc SQL Server; lỗi invalidation sau commit được log và không
  đảo ngược thay đổi DB đã thành công.

Các lệnh ghi/xóa Redis chạy đồng bộ. Khóa gom cache miss chỉ hoạt động trong một
instance; các lần đọc và ghi đồng thời có thể giữ snapshot cũ đến hết TTL. Hai cache
cũng không được đọc nguyên tử. Thay đổi ngoài các service ứng dụng cần xóa cache
liên quan hoặc chờ TTL. Timeline có thể chậm tối đa TTL nếu invalidation thất bại.

## Cấu hình và kiểm thử

```properties
CINEMA_CACHE_CHATBOT_ENABLED=true
CINEMA_CACHE_CHATBOT_MOVIES_TTL=5m
CINEMA_CACHE_CHATBOT_SHOWTIMES_TTL=60s
```

Các biến có trong `.env.example`; không cần thêm Redis service hay dependency mới.
Tắt flag sẽ dùng NoOpCache, giữ nguyên API và đọc dữ liệu từ DB.

```powershell
docker compose -f compose.dev.yml up -d --wait
$env:REDIS_TEST_PORT = '6379'
.\mvnw.cmd -pl backend -am verify
```

Integration test dùng Redis thật với prefix `cinema:chatbot-test:v1:` dành riêng
cho test, không FLUSHDB. Kiểm tra query count khi số phim tăng, API public/CSRF,
JSON/TTL độc lập, dataset rỗng, cập nhật phim/lịch, thêm/xóa phim và rollback.
Unit test kiểm tra batch 1.001 phim, snapshot bất biến, Redis fallback, input khác
nhau và thời gian request thay đổi khi dữ liệu nguồn vẫn giữ nguyên.

Số SQL nêu trên là kết quả fixture kiểm thử, không phải đo độ trễ production.
