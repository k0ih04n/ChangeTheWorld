# ChangeTheWorld: Mock & Replay

[English](README.md) · **Tiếng Việt**

Extension Burp Suite viết bằng Java 21, dùng để **thay nội dung response đi qua Proxy** bằng văn bản UTF-8 nhập trực tiếp, bytes của một file trên máy, hoặc nguyên một HTTP response tự soạn. Build bằng **Maven**, dùng Montoya API **2026.7**.

Extension dùng HTTP stack của Burp và cấu hình SOCKS/upstream proxy hiện có. Khi bật **Mock full response**, rule có hai chế độ:

- **Respond immediately**: chặn request khớp rule và trả ngay nội dung đã cấu hình bằng action `spoof` gốc của Montoya. Request không tới server.
- **Replace upstream response** (mặc định): request vẫn đi tới server như bình thường, extension đợi response thật rồi thay body.

**Mock chỉ áp dụng cho traffic Proxy.** Router và Offline có tùy chọn công cụ riêng, có thể áp dụng cho traffic từ các công cụ Burp khác.

## Build và cài đặt

Cần JDK 21+, Maven 3.9+ và mạng tới Maven Central ở lần build đầu. Burp phải hỗ trợ Montoya 2026.7 và Java 21. Khi nạp, extension kiểm tra Burp có hỗ trợ spoof response không. Nếu không, nó ghi log báo cần cập nhật Burp và không đăng ký handler nào. Tương thích với một bản Burp cụ thể vẫn cần tự kiểm tra thủ công.

```sh
mvn clean verify
```

Nạp **`target/ChangeTheWorld-0.5.6.jar`** qua **Extensions → Installed → Add → Java → Select file**. Dùng jar đã shade, **không** dùng `original-ChangeTheWorld-0.5.6.jar`. Montoya không đóng gói vào jar. Gson và RSyntaxTextArea được đóng gói sẵn ở package riêng nên không phải cài thêm gì.

## Rule và cách match

Mở tab **ChangeTheWorld**. Bấm thêm rule, sửa form bên phải rồi bấm **Save**. **Discard** khôi phục bản đã lưu (hoặc reset bản nháp mới). Đổi rule đang chọn khi còn sửa dở sẽ được hỏi trước khi bỏ thay đổi. Rule nhân bản là bản nháp cho tới khi Save. Menu **Actions** phía trên danh sách dùng để nhân bản, bật/tắt, di chuyển hoặc xoá rule. Công tắc bật/tắt toàn cục có hiệu lực ngay. Export/Import project nằm trong tab **Settings**.

Mỗi dòng rule hiển thị trạng thái bật, tên, methods, host/ports, path, kiểu override, số điều kiện và số lần thay thành công. Gõ vào ô lọc để lọc theo tên, host, path, methods hoặc ports. Bấm checkbox **On** để bật/tắt rule. **Ctrl+N** tạo rule mới; khi danh sách đang focus thì **Ctrl+D** nhân bản và **Delete** xoá (có xác nhận). Dòng đang sửa có dấu **●** khi còn thay đổi chưa lưu. Save kiểm tra và kích hoạt ở luồng nền; trong lúc đó các thao tác sửa bị khoá, lỗi validate hiện ngay trên form.

**Rule bật đầu tiên khớp sẽ thắng**, các rule sau không được thử. Nếu rule upstream lỗi thì trả response gốc. Nếu rule immediate lỗi thì trả lỗi cục bộ, không gửi tới upstream. Mọi quyết định được đưa ra một lần, lúc request được gửi đi.

| Trường | Lựa chọn |
|---|---|
| Protocol | `http`, `https` hoặc `any` |
| Host | **Exact** (không phân biệt hoa thường) · **Wildcard** `*.example.com` (subdomain mọi cấp, không gồm tên miền gốc; `*` đứng riêng = mọi host) · **Regex** (khớp toàn bộ, không phân biệt hoa thường) |
| Ports | `443`, `80,443`, `8000-8100` hoặc `*` |
| Methods | `GET`, `GET,POST` hoặc `*` (chuẩn hoá chữ hoa) |
| Path | **Exact** · **Prefix** · **Glob** (`**` đi qua `/`, `*` và `?` thì không, vd `/static/**/*.js`) · **Regex** (khớp toàn bộ); đều phân biệt hoa thường |
| Query string | Bật: so cả path lẫn query, kể cả thứ tự và encode. Tắt: bỏ qua query của request (path EXACT của rule cũng bỏ query khi lưu) |
| Điều kiện | Bao nhiêu dòng cũng được, tất cả phải đạt (AND); **NOT** đảo một dòng. Field: query param, header, cookie hoặc body; toán tử: exists, equals, contains, regex |
| Target scope | Tuỳ chọn: chỉ khớp URL nằm trong Target scope của Burp |

Chi tiết điều kiện: tên header không phân biệt hoa thường, tên query param và cookie thì có. Giá trị so phân biệt hoa thường; muốn không phân biệt thì dùng `(?i)` trong regex. Header hoặc param lặp lại thì đạt nếu một giá trị bất kỳ đạt. Giá trị query param được URL-decode trước khi so. Điều kiện body xét 64 KiB đầu của body request (decode UTF-8); **exists** nghĩa là body không rỗng. Regex của điều kiện **tìm** trong giá trị (neo bằng `^…$`), còn regex host/path phải khớp toàn bộ.

Regex là cấu hình tin cậy, nhưng mỗi lần đánh giá regex host, path hay điều kiện bị giới hạn 50 ms: quá hạn thì coi như không khớp và ghi log tối đa 1 lần/rule/phút. Pattern được compile lúc lưu/khôi phục cấu hình, không compile cho từng request. Path tối đa 16 KiB, host tối đa 1 KiB. Rule immediate không bao giờ khớp CONNECT/TRACE.

Rule tạo từ traffic mặc định lấy đúng protocol, hostname, port, method, path + query, không có điều kiện và bật tắt cache. Hãy xem lại trước khi Save; mở bản nháp không tự kích hoạt rule.

**Test rule:** chuột phải một request → **ChangeTheWorld → Test rules against this request**, hoặc nhập method và URL vào ô test trong tab. Hộp thoại liệt kê mọi rule theo thứ tự, khớp hay trượt và điều kiện trượt đầu tiên, rule thắng được làm nổi bật. Kết quả dùng cấu hình đã lưu (chưa tính thay đổi chưa Save). Test bằng URL không có header, cookie hay body nên các điều kiện đó báo "not evaluated".

## Respond immediately: bỏ qua server phản hồi chậm

1. Chọn một rule có sẵn (hoặc tạo rule phạm vi hẹp).
2. Ở tab **Response**, chọn **Execution → Respond immediately**.
3. Chọn Inline Body, Local File hoặc Raw HTTP Response và nhập nội dung thay thế.
4. Với Inline/File, đặt **Content-Type** rõ ràng, ví dụ `application/javascript`, `text/html; charset=utf-8` hoặc `application/json`. Ở **Response → Headers & cache**, đặt **Response status** (mặc định 200) và **Response headers** nếu cần, mỗi header một dòng. Raw HTTP dùng status/header trong editor của nó.
5. **Save**, rồi tải lại trang. Mục activity sẽ có `execution=IMMEDIATE`.

Rule cũ, rule schema 1 import vào và bản nháp mới đều mặc định là **Replace upstream response**. Phải chọn Respond immediately thì mới có hành vi mới, và chỉ có hiệu lực sau khi Save.

Mặc định: Inline là `200 OK` + `text/plain; charset=utf-8`, Local File là `200 OK` + `application/octet-stream`. Không có header gốc nào để dùng lại, nên CORS/CSP hay header khác phải tự cấu hình. Cookie và header của response đã bắt **không** bao giờ tự phát lại cho Inline/File.

Nếu rule immediate không đọc được file, vượt giới hạn đồng thời hoặc không tạo được response, nó trả **502** chung chung kèm `Cache-Control: no-store` và **không fallback về upstream**. Nếu ngay cả response lỗi cũng không tạo được thì request bị drop và ghi log. Trang lỗi không chứa đường dẫn file hay nội dung. Số lần thành công không tăng.

HEAD ở chế độ immediate trả header/độ dài nhưng không có body. Status 204/205 yêu cầu nội dung rỗng; 204 không có Content-Length. Request có Range/điều kiện vẫn nhận response đầy đủ, không tự tạo 206 hay 304. Rule immediate cho CONNECT/TRACE bị từ chối.

Kết nối trình duyệt → Burp và chứng chỉ HTTPS vẫn phải hoạt động. Hành vi DNS/TLS, HTTP/2 thực tế và tương tác với SOCKS/upstream proxy cần kiểm tra trên bản Burp đang dùng. Tài nguyên không khớp rule vẫn đi ra mạng như thường; extension không biến cả ứng dụng thành offline trừ khi bạn cung cấp đủ mọi tài nguyên.

## Router, Offline và Workspace (0.4.0)

### Luồng xử lý request

1. **Router** áp dụng route đầu tiên khớp, chỉnh request và xác định đích gửi.
2. **Mock** kiểm tra request Proxy đã qua Router. Nếu không có route khớp, Mock kiểm tra request gốc. **Respond immediately** trả response tại chỗ ở bước này.
3. **Offline** tra bản ghi theo request gốc của client. Nếu cần gọi server, Burp gửi request đã qua Router. **Replace upstream response** hoặc **Response Match & Replace** xử lý response theo rule Mock đã chọn. Điều kiện trên **Request** trong bảng Response Match & Replace đọc request đã qua Router.

Nếu Router gửi `api.example.test/v1/users` sang `uat.example.test/v2/users`, hãy đặt Conditions của Mock theo `uat.example.test` và `/v2/users`. Trong tab **Test** của rule Mock, nhập request ở dạng sau Router để mô phỏng đúng đầu vào. **Replace upstream response** có thể thay response của bản ghi Offline. **Response Match & Replace** chạy với response thật từ upstream.

**Response Match & Replace** hỗ trợ body văn bản UTF-8, gồm cả response nén gzip và deflate. Điều kiện body kiểm tra tối đa 64 KiB sau giải nén. Thao tác sửa body nhận tối đa 1 MiB cả trước và sau giải nén. Nếu body quá giới hạn, sai UTF-8 hoặc dùng encoding không hỗ trợ, điều kiện body không khớp, kể cả khi bật NOT. Bật **Disable cache and conditional/range requests for this rule** nếu cần lấy body mới từ server thay vì response 304.

- **Router**: chuyển request khớp sang host, scheme hoặc port khác, đi qua chính HTTP stack của Burp. Header `Host` mặc định đổi theo đích. Mỗi route có nhiều rule **Request Match & Replace** chạy theo thứ tự; mỗi rule hỗ trợ nhiều điều kiện trên path, method, host, protocol, port, header, query param hoặc body và tối đa 32 Replace chạy lần lượt. Điều kiện của mỗi rule được kiểm tra một lần; Replace sau nhận request đã được Replace trước sửa. Tab **Test** dùng editor HTTP gốc của Burp: Original sửa được, Modified chỉ đọc và cho xem trước request cùng đích gửi; Response chỉ đọc ở cột rộng bằng Request. Bấm **Run** để gửi request thật và xem response. Tùy chọn Rewrite redirects and cookies giúp ánh xạ Location, Content-Location và cookie từ target về host client. Mặc định chỉ áp cho Proxy; có thể tick thêm Repeater, Intruder, Scanner. Nếu biến đổi request lỗi, request bị dừng và ghi diagnostics.
- **Offline**: lưu response vào collection ngay trong project, lấy từ Proxy history, file HAR hoặc menu chuột phải. Các chế độ:
  - Strict: không bao giờ ra mạng; request chưa ghi nhận 504 và vào danh sách Missing.
  - Hybrid: request chưa ghi thì đi lên server. Bật **Record misses** cạnh **Hybrid** để ghi response đủ điều kiện. Tắt tùy chọn này nếu muốn gọi server khi thiếu bản ghi mà không lưu thêm. Vào **Replay options → Recording filters** để lọc theo host, path, method, status hoặc Content-Type. Bật **Record new hosts that match the filter** nếu muốn ghi từ origin mới.
  - Record: luôn lên server và cập nhật bản ghi.

  Ngoài ra có snapshot và khôi phục, so sánh hai bản bằng Comparer, sửa bằng IDE (mỗi lần lưu là áp ngay), export/import `.ctw.zip`. "Go offline" ghim các host đã ghi trong hostname overrides.

  Chọn một dòng trong collection để mở response trong editor gốc của Burp bên dưới bảng. **Find** dùng chức năng tìm kiếm của editor. **Edit → Save** tạo snapshot trước khi cập nhật bản ghi, còn **Cancel** bỏ bản nháp. Có thể sửa body UTF-8 tối đa 1 MiB, gồm gzip/deflate đọc được. Các response nhị phân vẫn xem được ở chế độ chỉ đọc.
- **Workspace**: thanh trên cùng và menu ChangeTheWorld của Burp chuyển cả Mock, Route và Offline bằng một lần chọn. Tab **Settings** cạnh Offline có Export/Import project dạng `.ctw-project.zip`, cho chọn từng Mock rule và Route; Import mặc định thêm, có Override riêng theo nhóm. Gói project gồm cả bản ghi và snapshot Offline, cùng file cục bộ nếu chọn.
- Proxy history có ghi chú `CTW mock …`, `CTW route …`, `CTW replay …`.

Chi tiết đầy đủ ở README.md tiếng Anh.

### Import Offline từ Proxy History

Mở **Offline → Import → From Proxy history…** để lọc trước khi đưa bản ghi vào collection:

- **Add rule**: lọc host, URL/path, method, header, query, cookie, body của request; hoặc status, Content-Type, header, body của response. Kết hợp **All rules (AND)** hoặc **Any rule (OR)** và tick **NOT** để loại trừ. Có Equals, Contains, Exists, Regex; preset thêm nhanh điều kiện 2xx, JSON hoặc body không rỗng.
- Cấu hình xong thì bấm **Apply rules** để lọc và xem trước; bấm **Start importing** sau khi chọn các response cần nhập. Apply rules chưa ghi bản ghi vào collection. Chọn cách xử lý request lặp: ưu tiên **2xx có body** (mặc định), **mới nhất sau khi lọc**, **cũ nhất sau khi lọc**, hoặc **chọn thủ công**. Tick một bản sẽ bỏ tick bản khác của cùng request. Mới/cũ dựa trên thời điểm bắt request trong Proxy History, rồi đến ID.
- Dialog giữ mở và cập nhật progress: số đã quét/khớp/bị lọc khi áp rules, rồi số đã xử lý/tổng cùng số thêm/giữ lại/bỏ qua lúc import. **Cancel** yêu cầu dừng tác vụ đang chạy; các bản đã nhập được giữ lại và kết quả cuối hiển thị ngay trong dialog. Tool chờ thao tác hiện tại kết thúc trước khi cho chạy tiếp. Rules/options được khóa khi đang xử lý; cần Apply rules lại trước lượt import tiếp theo.
- **Keep existing recordings** mặc định bật để bảo vệ dữ liệu đã có, được kiểm tra lại khi ghi. Bỏ tick để thay thế; snapshot tự động giúp khôi phục. Tên collection đích được giữ cố định khi mở cửa sổ và được tạo nếu chưa có, kể cả project mới. Bộ lọc hợp lệ được nhớ riêng trong project.
- Ví dụ: **Request host Contains `api.test`**, **Response status Equals `200`**, **Response body NOT Contains `expired`** sẽ loại response lỗi trước khi chọn bản trùng. Request có body khác nhau vẫn được lưu riêng.
- Dữ liệu lấy từ response được lưu trong Proxy History, có thể gồm response do CTW Mock/Replay tạo, lỗi Strict 504 hoặc response đã chỉnh sửa. Dùng rules để chọn dữ liệu cần nhập; có thể giới hạn theo **Target scope**. Preview tối đa 20.000 bản khớp. Body được xét trong 64 KiB đầu theo UTF-8; response hỗ trợ giải nén gzip/deflate. Encoding không hỗ trợ hoặc dữ liệu không đọc được sẽ không khớp, kể cả điều kiện NOT.
- Chọn **Add preset → Static assets** để giữ CSS, JavaScript, ảnh và font theo Content-Type. Bật **Include HTML pages** để lấy thêm HTML/XHTML. Preset thu hẹp kết quả của các rule hiện có, kể cả khi dùng OR.
- Thời hạn 50 ms của mỗi regex bắt đầu sau khi đã đọc/giải mã dữ liệu. Timeout được đếm riêng trên dialog, không gộp vào bản bị lọc bình thường; NOT không biến timeout thành kết quả khớp. Với OR, một điều kiện khác khớp vẫn có thể chọn response đó.
- Các bản đã chọn được ghi theo capture time/ID tăng dần để replay ưu tiên capture mới nhất khi bỏ qua cache-buster, đổi thứ tự query hoặc không có body POST khớp. Sửa rules/options cần Apply rules lại trước khi import; đóng cửa sổ sẽ yêu cầu dừng tác vụ đang chạy.

## Không gian làm việc

**Response** là tab mặc định, gồm **Content** để sửa nội dung và **Headers & cache** để đặt status, header, chính sách cache. **Match & conditions** gom host/path/port/method, query, Target scope và điều kiện; khu **Test saved rules** kiểm tra rule đã lưu mà không gửi request ra mạng. **New rule** và **Actions** nằm ngay trên danh sách rule; **Discard**, **Save** thống nhất ở góc dưới bên phải. Tên rule và tóm tắt phạm vi luôn hiện phía trên các tab. Thanh rule bên trái co giãn được hoặc ẩn bằng nút **Rules**. Activity mặc định thu gọn, mở bằng **Activity**. **Focus editor** ẩn cả hai panel và khôi phục khi tắt. **Ctrl+S / Cmd+S** để lưu rule.

Router chia thành **Route settings** (điều kiện request và đích/header), **Match & replace**, **Test**. Offline tách quản lý collection/import khỏi chế độ replay, tùy chọn và DNS; bộ lọc giãn theo cửa sổ. Bảng giãn hết vùng hiển thị, tiêu đề và dữ liệu số căn phải đồng nhất. Thanh Workspace tự chuyển lên hàng riêng khi cửa sổ hẹp để không che các tab.

Thông báo thao tác xuất hiện ở góc dưới bên phải cửa sổ, chỉ giữ thông báo mới nhất và tự đóng khi đổi tab hoặc unload extension. Thông báo dài được rút gọn theo chiều rộng màn hình để không che hàng đang thao tác.

Inline Body dùng editor RSyntaxTextArea với:

- Số dòng, tô màu cú pháp, highlight dòng hiện tại và cặp ngoặc, folding, auto-indent, undo/redo.
- Tự nhận ngôn ngữ theo Content-Type/path (JavaScript, JSON, HTML, CSS, XML), có thể chọn tay.
- Theme sáng/tối/tự động, font tối thiểu 14pt, zoom font, bật/tắt xuống dòng.
- **Ctrl+F** mở Find, **Ctrl+H** mở Replace. Enter/F3 tìm tiếp, Shift+F3 tìm lùi, Esc đóng.
- Tuỳ chọn phân biệt hoa thường, nguyên từ và Java regex. Replace/Replace all hỗ trợ nhóm bắt như `$1` ở chế độ regex. Ctrl+Z hoàn tác. Replace all kiểm tra kích thước trước khi sửa buffer.

**Nội dung lớn:** nội dung trên 1 MiB, hoặc có dòng dài hơn 10 000 ký tự (thường gặp ở JS minified), được mở ở chế độ nội dung lớn: tắt folding, tô màu cú pháp, highlight ngoặc/dòng hiện tại và wrap; banner có nút **Enable highlighting** nếu bạn chấp nhận chậm hơn. Nội dung trên 256 KiB được nạp ở luồng nền (editor hiện buffer rỗng chỉ đọc kèm "Loading…"); đổi rule giữa chừng thì lần nạp cũ bị huỷ, và **Save** bị từ chối cho tới khi nạp xong.

**Format JSON** in đẹp JSON hợp lệ (số giữ nguyên dạng chữ) trong một lần sửa, undo được. **Replace all** và format JSON lớn chạy ở luồng nền; nếu bạn sửa text trong lúc đó thì kết quả bị bỏ, kèm thông báo "Text changed; run again". Regex của Replace all dừng sau 5 giây.

Tìm kiếm highlight tối đa 500 kết quả. Buffer trên 2 MiB chỉ highlight kết quả đang chọn. Tìm kiếm chỉ chạy khi yêu cầu, không quét lại sau mỗi phím. **Raw HTTP Response** dùng editor gốc của Burp; Local File dùng editor ngoài của bạn.

## Các kiểu override

**Inline Body**: nhập văn bản UTF-8. Ở chế độ upstream, status, header phù hợp, cookie và security header gốc được giữ. Ở chế độ immediate thì dùng status/header đã cấu hình. Charset khai báo được chuẩn hoá thành UTF-8. Content-Type để trống thì giữ media type gốc; có giá trị thì ghi đè.

**Local File**: chọn đường dẫn tuyệt đối bằng Browse. File được **đọc lại ở mỗi lần khớp**, kể cả file nhị phân, nên sửa file bằng editor ngoài là có hiệu lực ngay, không cần tạo lại rule. File thiếu, không đọc được, không phải file thường hoặc quá lớn đều lỗi an toàn. Nội dung file không bao giờ được thực thi, theo dõi hay phục vụ qua listener.

**Raw HTTP Response**: dùng editor HTTP response của Burp. Nhập status line, header, dòng trống và body UTF-8:

```http
HTTP/1.1 200 OK
Content-Type: application/json; charset=utf-8

{"featureEnabled":true}
```

Header/status sai định dạng, body nén hoặc chunked, raw 1xx/206/304 và Content-Range đều bị từ chối. Dùng Local File cho nội dung nhị phân. Header của raw thay toàn bộ header gốc, nên hãy tự thêm cookie/security header muốn giữ. Content-Length được chuẩn hoá.

## Quy trình sửa JavaScript

1. Duyệt ứng dụng được phép kiểm thử qua Burp, tìm response JavaScript trong **Proxy → HTTP history**.
2. Chuột phải → **ChangeTheWorld → Export Body and Create Local File Override…**.
3. Chọn file, ví dụ `/absolute/path/testing/app.js`, xác nhận ghi file. Extension mở bản nháp Local File phạm vi hẹp; xem lại rồi **Save**.
4. Sửa file bằng editor ngoài và lưu.
5. Tải lại trang. Xem panel activity và số lần khớp tăng lên. Trong DevTools → Network, kiểm tra JavaScript nhận được đã có thay đổi. Thêm một comment như `/* CTW local edit */` cho dễ so sánh.
6. Sửa/lưu/tải lại tiếp: lần khớp sau đọc bytes mới của file.

Action **Create Override** thì tạo bản nháp Inline Body từ response, kèm editor raw đã điền sẵn status/header gốc và nội dung đã giải mã.

Export body hỗ trợ identity, gzip và deflate (zlib), có giới hạn kích thước giải nén. Brotli (`br`), encoding chồng nhau và raw-deflate không được hỗ trợ: hãy bắt response không nén hoặc chọn file có sẵn. Override Local File/Inline vẫn thay được response nén từ upstream mà không cần giải nén.

## HTTP và cache

- Mọi nội dung thay thế đều không nén, không chunked. Các header Content-Length cũ, Content-Encoding, Transfer-Encoding, Trailer, range, validator, digest, Age và hop-by-hop bị bỏ. Content-Length mới bằng số byte thay thế (raw 204 thì không có).
- Ở chế độ upstream, response gốc **HEAD, 1xx, 204, 205, 206, 304** đi qua nguyên vẹn và có mục activity giải thích.
- Tuỳ chọn **Disable cache** theo rule thêm `Cache-Control: no-store, no-cache, must-revalidate`, `Pragma: no-cache`, `Expires: 0`, và bỏ If-None-Match, If-Modified-Since, If-Range, Range khỏi request khớp rule upstream đó. Authorization và Cookie được giữ nguyên.
- Cache của trình duyệt và service worker có thể không gửi request qua mạng. Hãy tắt cache trình duyệt hoặc bỏ qua service worker khi test.

## Lưu trữ, sao lưu và chẩn đoán

Rule, thứ tự, đường dẫn file, nội dung và trạng thái được lưu qua `api.persistence().extensionData()` theo schema có phiên bản (hiện là schema 3, thêm các field match nâng cao và điều kiện). Schema 1 và 2 được migrate tự động với ý nghĩa không đổi: rule cũ giữ chế độ upstream, EXACT/REGEX chuyển thành host mode và path mode tương ứng. Bản extension cũ không đọc được schema mới hơn, nên hãy export bản sao lưu trước khi nâng cấp nếu có thể phải hạ cấp. Rule không bao giờ lưu vào global preferences.

Có file project Burp thì cấu hình thuộc project đó. Không có thì Montoya giữ trong bộ nhớ: hãy dùng **Settings → Export project…** trước khi thoát Burp và **Import project…** để khôi phục. Nội dung export có thể nhạy cảm, hãy chọn nơi lưu phù hợp.

Panel activity giữ 300 sự kiện, gồm thời gian, rule, method, URL đã che giá trị query, kiểu và kết quả. Không log body, header Authorization hay cookie. Số lần khớp và activity chỉ tồn tại trong phiên.

Giới hạn: body thay thế/giải mã 16 MiB, phần header raw 64 KiB, 500 rule, 32 điều kiện mỗi rule (tên 256, giá trị 4 096 ký tự), điều kiện body xét 64 KiB đầu, cấu hình khoảng 32 MiB. Tối đa 4 thao tác tạo nội dung chạy đồng thời. Quyết định upstream đang chờ tối đa 512 mục, khoảng 64 MiB và hết hạn sau 10 phút. Sửa rule chỉ áp dụng cho request mới. Đọc/ghi file của ứng dụng không bao giờ chạy trên EDT của Swing.

## Kiểm thử và phát triển

```sh
mvn test
mvn clean verify
```

Test chạy không cần Burp, nhưng không chứng minh được tương thích thực tế với Burp hay trình duyệt.

- [Nghiên cứu API immediate response](docs/IMMEDIATE_RESPONSE_RESEARCH.md)
- [Kiến trúc và kiểm chứng API](docs/ARCHITECTURE.md)
- [Hướng dẫn phát triển](docs/DEVELOPMENT.md)
- [Kết quả test tự động](docs/TEST_RESULTS.md)
- [Checklist kiểm thử thủ công (chưa chạy)](docs/MANUAL_TESTS.md)
- [Changelog](CHANGELOG.md)
- [Hồ sơ submit BApp Store](docs/BAPP_SUBMISSION.md)

## Người đóng góp

- [@k0ih04n](https://github.com/k0ih04n): Match & Replace cho request trong Router, tab Router Test và export/import project ([#4](https://github.com/nquangit/ChangeTheWorld/pull/4), 0.5.5)

## Giấy phép

[MIT](LICENSE)
