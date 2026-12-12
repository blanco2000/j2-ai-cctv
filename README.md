# Smart AI CCTV (Samsung Galaxy J2 Prime)

Mengubah HP lama Samsung Galaxy J2 Prime (Android 6.0.1) menjadi CCTV pintar yang bisa diajak ngobrol lewat Telegram.
Anda bertanya di Telegram → HP memotret → Gemini membaca foto → jawaban + foto dikirim balik.

Contoh:
- "di sana hujan nggak?" → foto halaman + "Iya, jalanan terlihat basah dan ada genangan…"
- "motornya masih ada?" → foto + jawaban dari foto terbaru

## Fitur
- **Tanya bebas**: setiap pesan teks memicu foto baru, lalu dijawab AI berdasarkan foto itu. Ingat 6 tanya-jawab terakhir, jadi pertanyaan lanjutan ("kalau sekarang?") tetap nyambung.
- **/foto**: foto + penjelasan kondisi (cuaca, terang/gelap, ada orang/kendaraan).
- **/fotosaja**: foto tanpa AI (hemat kuota).
- **/pantau 30**: laporan foto otomatis tiap N menit (minimal 5). **/stop** untuk berhenti.
- **/jaga_on** / **/jaga_off**: deteksi gerakan di HP. Gemini menyaring gerakan, jadi peringatan hanya dikirim kalau ada orang atau kendaraan, bukan daun atau kucing.
- **/flash_on** / **/flash_off**: pakai flash saat memotret malam hari.
- **/status**: baterai, suhu, status fitur.
- **/reset**: hapus riwayat obrolan.
- Hanya ID Telegram yang diizinkan yang bisa memakai bot.
- Berjalan sebagai service latar belakang: layar boleh mati, menyala otomatis setelah HP restart.

## Unduh APK
1. Buka tab **Actions** di repo ini → pilih run terbaru **Build AI CCTV APK** yang sukses.
2. Di bagian **Artifacts**, unduh **SmartAICCTV-J2Prime** (file zip) lalu ekstrak `app-debug.apk`.
3. Pindahkan ke J2 Prime dan pasang (izinkan *Sumber tidak dikenal* di Pengaturan > Keamanan).

## Persiapan
1. **Bot Telegram**: buat lewat @BotFather, salin token-nya. Buka bot Anda lalu tekan **Start**.
2. **ID Telegram Anda**: kirim pesan apa saja ke bot setelah aplikasi berjalan. Kalau ID belum diisi, bot membalas dengan ID Anda. Bisa juga cek lewat @userinfobot.
3. **Gemini API key** dari Google AI Studio.

## Pemasangan di HP
1. Buka aplikasi **Smart AI CCTV**, izinkan akses kamera.
2. Isi Gemini API Key, Bot Token, ID Telegram, dan lokasi kamera (misal "teras depan menghadap jalan").
3. Tekan **SIMPAN & MULAI**. Telegram akan menerima pesan "CCTV J2 Prime online".
4. Tekan **Matikan optimasi baterai** lalu pilih aplikasi ini → *Jangan optimalkan*.
5. Kirim `/foto`. Jika fotonya miring, ubah **Putar foto** (biasanya 90 jika HP dipasang tegak), lalu SIMPAN & MULAI lagi.

## Tips & keamanan
- Biarkan HP tercolok charger dan pakai WiFi yang stabil.
- **Baterai lama yang dicas terus bisa menggembung.** Pasang di tempat teduh dan berventilasi, cek `/status` (peringatan muncul jika suhu ≥ 45°C), dan periksa fisik baterai secara berkala. Kalau baterai sudah menggembung, jangan dipakai lagi.
- `/jaga_on` membuat kamera menyala terus, jadi HP lebih hangat dan lebih banyak memakai kuota Gemini.
- Model default `gemini-flash-latest` selalu mengikuti model Flash terbaru. Kalau muncul error model tidak ditemukan, isi nama model lain dari Google AI Studio.
- API key tersimpan di HP saja (SharedPreferences privat), tidak ada di kode.

## Struktur kode
- `MainActivity` – layar pengaturan
- `CctvService` – service latar depan: polling Telegram, perintah, laporan rutin, deteksi gerakan
- `CameraHelper` – kamera tanpa layar (API Camera lama, stabil di Android 6) + deteksi gerakan
- `TelegramApi`, `GeminiApi`, `Http` – pemanggilan API tanpa library tambahan
- `BootReceiver` – menyala otomatis setelah restart
