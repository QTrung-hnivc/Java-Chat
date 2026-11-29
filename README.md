# Java Chat

Ứng dụng chat nhiều phòng trong mạng LAN, viết bằng **Java Swing thuần** + **SQLite**.
Một máy chạy `ChatServer`, các máy còn lại chạy `ChatClient` và kết nối tới địa chỉ IP
mà server hiển thị. Tài khoản, phòng, thành viên và toàn bộ tin nhắn được lưu trong
`chat.db`, nên tắt server mở lại vẫn còn nguyên.

## Tính năng

- **Tài khoản**: tự đăng ký ngay trên client (tên đăng nhập + mật khẩu + tên hiển thị),
  đăng nhập lại từ máy khác. Mật khẩu băm bằng PBKDF2-HMAC-SHA256 (120.000 vòng, salt 16 byte).
- **Nhiều phòng**: phòng công khai ai cũng thấy, phòng riêng chỉ thành viên mới thấy.
  Ai cũng tạo được phòng và trở thành chủ phòng; tên phòng có thể trùng nhau (mỗi phòng
  có id riêng). Chủ phòng xoá được phòng của mình.
- **Phòng mặc định** `PHÒNG CHAT` được tạo sẵn và tự động tham gia sau khi đăng nhập.
- **Lịch sử**: vào phòng thấy 50 tin gần nhất; cuộn lên đầu để tải thêm 50 tin cũ hơn.
- **Danh sách online theo từng phòng**, cập nhật ngay khi có người vào/rời.
- **Chủ phòng** thêm thành viên bằng tên đăng nhập, mời ra hoặc cấm (ban). Người bị cấm
  không vào lại được cho tới khi được bỏ cấm. Chủ phòng rời phòng vẫn giữ quyền chủ.
- **Xoá tin nhắn**: xoá vĩnh việt (hard delete). Tác giả xoá tin của mình, chủ phòng xoá
  mọi tin trong phòng, quản trị server xoá bất kỳ tin nào. Tin đã bị xoá hiện là
  "Tin nhắn đã bị xoá".
- **Giao diện server** có 4 tab: Nhật ký, Người dùng, Phòng, Tin nhắn; mỗi tab có nút
  **Xoá dữ liệu xoá mềm** — xóa vĩnh việt toàn bộ tin nhắn và phòng đã được đánh dấu xoá.
- Giao diện client tối, bong bóng chat, tin của mình bên phải, thông báo hệ thống,
  "ai đó đang nhập…", `Enter` gửi / `Shift + Enter` xuống dòng.
- Tự nhớ tên đăng nhập / IP / cổng lần trước (`%USERPROFILE%\.javachat_last`).
- Server chạy được không cần cửa sổ: `java -cp ".;lib/*" ChatServer --console 5050`.

## Yêu cầu

- JDK 17 trở lên (đã kiểm thử với JDK 21).
- Hai máy trong cùng mạng LAN, hoặc chạy cả hai trên một máy để thử.
- Thư mục `lib/` đi kèm đã có sẵn:
  - `sqlite-jdbc-3.46.1.3.jar`
  - `slf4j-api-1.7.36.jar`
  - `slf4j-nop-1.7.36.jar`

## Chạy thử trên một máy

Mở **hai** cửa sổ dòng lệnh:

```bat
run-server.bat
run-client.bat
```

Trong client: nhập địa chỉ `127.0.0.1`, cổng `5050`, bấm **Đăng ký** để tạo tài khoản
đầu tiên, rồi đăng nhập. Mở thêm một client nữa (tài khoản khác) để thấy tin nhắn của
người thứ hai.

## Chạy giữa hai máy trong LAN

1. Máy A chạy `run-server.bat`. Cửa sổ server hiện **ĐỊA CHỈ LAN**, ví dụ
   `192.168.1.42:5050`. Bấm **Sao chép** để copy.
2. Máy B chạy `run-client.bat` (chỉ cần `ChatClient.java`, không cần `lib/`), nhập địa
   chỉ đó và cổng `5050`.
3. Nếu không kết nối được: cho phép Java qua Windows Firewall ở máy A
   (lần đầu chạy Windows sẽ hỏi), và kiểm tra hai máy có cùng mạng LAN không.

Muốn chat qua Internet: mở cổng 5050 trên router (port forwarding) về máy chạy server,
rồi client nhập IP công khai. Cách này không mã hoá — chỉ nên dùng để thử.

## Cơ sở dữ liệu

- Mặc định dùng `chat.db` trong thư mục làm việc. Đổi bằng `--db <đường dẫn>`:
  `java -cp ".;lib/*" ChatServer --db D:\data\chat.db`
- Cổng mặc định 5050, đổi bằng tham số đầu tiên hoặc `--console <cổng>`.
- Schema đầy đủ ở [`schema.sql`](schema.sql). Các bảng:
  `users`, `rooms`, `room_members`, `room_bans`, `messages`, `sessions`.
- Xoá phòng và xoá tin là **xoá mềm** (`deleted_at`), dữ liệu vẫn còn trong tệp DB.
- Nội dung tin nhắn lưu dạng văn bản thường; chỉ trên đường truyền mới base64.

Sao lưu: dừng server rồi copy `chat.db` (và `chat.db-wal` nếu có) sang nơi khác.

## Cấu trúc

| Tệp | Vai trò |
| --- | --- |
| `ChatServer.java` | Giao diện server + `Hub` (giao thức) + `Database` (SQLite), dùng chung cho `--console` |
| `ChatClient.java` | Toàn bộ client, **tự chứa** — copy mỗi tệp này sang máy khác vẫn chạy |
| `schema.sql` | Schema tham khảo của `chat.db` |
| `lib/` | Driver SQLite + SLF4J (chỉ server cần) |
| `run-server.bat`, `run-client.bat` | Biên dịch UTF-8 rồi chạy |

Luồng trong server: một luồng `accept`, mỗi kết nối một luồng đọc; mọi thao tác DB đi
qua `Database` có `synchronized`. Ghi dùng `PrintWriter` có `autoflush`.

Luồng trong client: một luồng đọc socket, mọi cập nhật giao diện được đẩy về EDT bằng
`SwingUtilities.invokeLater`, nên giao diện không bao giờ bị chặn bởi mạng.

## Giao thức

Văn bản UTF-8, mỗi thông điệp một dòng. Mọi chuỗi tự do (tên, nội dung) được **base64**
để dấu cách, dấu xuống dòng hay tiếng Việt không thể phá khung truyền.

| Chiều | Thông điệp | Ý nghĩa |
| --- | --- | --- |
| Client → Server | `REGISTER <user> <display> <pass>` | Tạo tài khoản (tự đăng nhập luôn) |
| Client → Server | `LOGIN <user> <pass>` | Đăng nhập |
| Client → Server | `ROOMS` | Lấy danh sách phòng |
| Client → Server | `CREATE <tên> <0\|1>` | Tạo phòng công khai/riêng |
| Client → Server | `JOIN <id>` / `LEAVE <id>` | Vào / rời phòng |
| Client → Server | `MSG <roomId> <nội dung>` | Gửi tin nhắn |
| Client → Server | `HISTORY <roomId> <beforeId> <limit>` | Tải lịch sử cũ hơn |
| Client → Server | `MEMBERS <roomId>` | Xem thành viên + danh sách cấm |
| Client → Server | `ADD <roomId> <user>` | Chủ phòng thêm thành viên |
| Client → Server | `KICK <roomId> <userId> <0\|1>` | Mời ra / cấm |
| Client → Server | `UNBAN <roomId> <userId>` | Bỏ cấm |
| Client → Server | `DELMSG <roomId> <msgId>` | Xoá tin (tác giả hoặc chủ phòng) |
| Client → Server | `DELROOM <roomId>` | Chủ phòng xoá phòng |
| Client → Server | `TYPING <roomId> <0\|1>` | Bắt đầu/dừng gõ |
| Client → Server | `QUIT` | Đăng xuất |
| Server → Client | `WELCOME <id> <user> <display>` | Đăng nhập thành công |
| Server → Client | `ROOM ...` + `ROOMSEND` | Danh sách phòng |
| Server → Client | `JOINED <id> <tên> <ownerId> <private> <role>` | Đã vào phòng |
| Server → Client | `HIST ...` + `HISTEND <id> <before> <more>` | Lịch sử |
| Server → Client | `MSG <roomId> <msgId> <userId> <sender> <ts> <deleted> <body>` | Tin nhắn |
| Server → Client | `ROSTER <roomId> <id> <tên> ...` | Người đang online trong phòng |
| Server → Client | `SYS`, `TYPING`, `MSGDEL`, `ROOMDEL`, `KICKED`, `ADDED` | Thông báo |
| Server → Client | `MEMBER`, `BAN`, `MEMBERSEND` | Dữ liệu hộp thoại thành viên |
| Server → Client | `ERR <mã> <thông báo>` | Lỗi |

## Hạn chế

- Không mã hoá (TLS); mật khẩu được băm khi lưu nhưng vẫn truyền thô trong LAN.
- Chưa gửi được tệp/ảnh, chưa có emoji màu (Java2D không tự đổi font cho emoji).
- Không có tìm kiếm tin nhắn, không có thông báo khi offline.
- Chủ phòng không chuyển nhượng quyền; phòng không có ai vẫn tiếp tục tồn tại.
