# Şarj Adası — Final Rapor

**Tarih:** 12 Aralık 2026
**Kapsam:** Yalnızca şarj adası / pil özelliği. HyperBridge'in diğer bileşenlerine dokunulmadı.
**Durum:** Merge edildi / ediliyor (aşağıda commit'ler).

---

## 1. Yönetici özeti

Altı tur geri bildirim sonunda şarj adası özelliği şu noktaya geldi:

- Ekranda gösterilen her sayı cihazdan okunuyor; uydurma yok.
- Voltaj hiçbir hesaplamanın temeli değil — yalnızca makullük kontrolü ve son çare.
- Yüzde artık `24,9`'a zıplamıyor; ondalıklar düzgün ilerliyor.
- Metinlerde ham `%1$d` / `%1$s%%` jetonu kalmadı.
- APK gerçekten kuruluyor (imza sabitlendi).

Ölçülebilir sonuç: **116 şarj birim testi + 3 kaynak-parity testi geçiyor**, 22 dil dosyası doğrulanıyor, CI'da Unit Tests ve Build APK yeşil.

---

## 2. Çözülen sorunlar

### 2.1 Yüzde `.9`'da takılıyordu (Tur 6)

**Belirti (cihazdan):** `23,6` düzgün ilerledi → `23,9`'da uzun süre kaldı → sonra `24,0` yerine doğrudan `24,9`, ardından her adımda `25,9`, `26,9`, `27,9`.

**Kök neden:** Sistemin tam yüzdesi değiştiğinde tahmin, *eski* tam yüzde içinde ulaştığı kesri koruyup farkı ekliyordu:

```
23.9  (pencerenin tepesi)
24 gelir →  23.9 + 1 = 24.9
```

`24.9` pencerenin `[24.0, 24.9]` üst sınırı olduğu için tırmanacak yer kalmıyordu; dolayısıyla *sonraki* tam yüzde de ancak aynı şekilde girilebiliyordu. `24,0` hiçbir zaman gösterilmiyordu.

**Düzeltme:** Değer artık yeni tam yüzdenin içine **yeniden demirleniyor**. Kalan yakıt sayacından gelen aday mutlak bir doluluk olduğu için sadece kırpılıyor; sadece bir *adım* olan aday ise yeni yüzdenin hemen içine yerleştiriliyor. Deşarjda pencere tepesinden giriliyor (düşen pilin gerçekte saklandığı yer).

**Kanıt:** Üç test, bildirilen davranışı birebir üretiyor — eski kodda `entered 24 at 24.9` ile **başarısız**, yeni kodda **geçiyor**.

### 2.2 Metinde ham jetonlar (Tur 6 ve 7)

| Belirti | Kök neden | Düzeltme |
|---|---|---|
| `about %1$d%% of the original capacity` | Pil ayarı sağlık ipucu format string'ti ama hiçbir çağıran argüman vermiyordu (sayı zaten bir üst satırda) | 22 dilde düz cümle yapıldı |
| `%4` (Türkçe) | Çeviride kaçışlı `%%` — `%%%1$d` | `%1$d%%` olarak düzeltildi |
| `%1$s%%` ekranda | Eksik anahtar İngilizce tabana düşüyordu; hiçbir test her dilde varlığını denetlemiyordu | Parity testi eklendi |
| İçe aktarma hatası | `String.format`; istisna mesajındaki `%` çevrim hatası üretiyordu | Birebir yerine koyma |

### 2.3 İstatistik ekranı hiç çevrilmemişti (Tur 7)

38 `charging_stats_*` metninin **tamamı** 20 dilde İngilizceydi — ekranın bütünü (`Battery statistics`, `Right now`, `Rate`, `Clear history`, boş durum paragrafı). 47 anahtar × 20 dil çevrildi; ayrıca `Adapt to load` plan seçeneği ve kalan iki ada metni.

### 2.4 "Pil kalibrasyonu" harf harf alt alta (Tur 7)

Kart, başlık ve sayıyı tek satırda tutuyor, başlık boş genişliği alıyordu; uzun çeviri sayının yanında dikey harf sütununa sıkışıyordu. Başlık artık ihtiyacı kadar (en fazla 2 satır) alıyor, sayı kalan genişliği alıyor; ikisi de üç noktayla kısalıyor.

### 2.5 APK kurulmuyordu (Tur 6)

**Kök neden:** Yeni bir CI runner'da `~/.android` yok; AGP her koşuda **rastgele bir debug anahtarı** üretiyordu. Farklı anahtarla imzalanmış yeni build, öncekinin üzerine kurulamaz ve Android bunu düz "dosyada sorun var" olarak bildirir.

**Düzeltme:**
- Sabit, repoya eklenmiş debug keystore (`keystore/debug.p12`), debug build type'a bağlandı.
- CI, sertifika SHA-256 özetini bu anahtarla karşılaştırıyor; sessizce üretilmiş anahtara düşerse build kırılıyor.
- `.apk` düz release asset olarak yayınlanıyor (artifact zip telefonda açılmıyordu).

### 2.6 Voltaj ve kapasite modeli (Tur 1–2, 5)

- Voltaj artık sabit 3,85 V değil, seri hücre sayısıyla ölçeklenen bir **eğri** (3,6 V boş – 3,9 V nominal – 4,5 V dolu) ve tam ters çevrilebiliyor. Ancak **hiçbir hesabın temeli değil**; yalnızca makullük kontrolü.
- Kapasite telefonun bildirdiği paket toplamı olarak alınıyor; **15 000 mAh**'a kadar ön ayar (tavan 20 000). Seri/paralel seçimi paketi tarif eder, sayıyı **yeniden ölçeklemez**.
- Hesaplar şarj sırasındaki davranıştan yürüyor: şarj cihazı girişinden paketin aldığı çıkarılınca telefonun kendine ayırdığı güç kalır — bu, cihaz/şarj cihazı bazında öğreniliyor (Tur 5'in "sadece şarjdayken çalışır" ilkesi).
- Kurulum ekranı bir kez kapatılınca bir daha açılmıyor (kapatma kalıcı).

---

## 3. Değişen dosyalar

**PR #5 (merge edildi → `2753692`):** 56 dosya. Şarj servisi (`ChargingIslandController`, `ChargingLoadModel`, `UsageAnalyzer`, `BatteryPercentEstimator`, `DeviceDiagnostics`), ayar ekranları, 21 dil dosyası, debug keystore, CI iş akışları.

**PR #6 (bu rapor ile merge):** 22 dosya, +1111/−2 — hepsi bu özelliğe ait:

| Dosya | Değişiklik |
|---|---|
| `ui/screens/settings/BatteryStatsScreen.kt` | Kalibrasyon kartı başlık/sayı yerleşimi |
| `res/values*/strings.xml` (20 dil) | 47 metin × 20 dil |
| `test/.../StringResourceParityTest.kt` | Kaynak guard'ı (3 test) |

**Dokunulmayanlar:** Bildirim okuyucu, VPN, ekran kaydı, widget motoru, tema, yedekleme, veritabanı göçleri, navigasyon altyapısı. `git diff` ile doğrulandı: PR #6'da bu bileşenlerden tek satır yok.

---

## 4. Çeviri politikası (Tur 8 kararı)

Bu özelliğin metinleri bir kez, İngilizce olarak `values/strings.xml` içinde yazılır; bir dil henüz doldurulmadıysa **İngilizceye düşer**. Hiçbir çeviri oranı zorunlu değil.

Guard testinin reddettiği tek şey **kayma**:
- Bir çeviri argümanları konusunda tabanla uyuşmazsa build kırılır (ham jetonların ekrana çıkması bu yüzdendi).
- Bir dil önceden sahip olduğu metinleri sessizce kaybederse build kırılır; dil başına kapsam yalnızca **yükseltilebilen** bir taban.

**Mevcut kapsam:** 163 şarj/pil metni, 20 dilin hepsinde mevcut; 158'i gerçekten çevrili. Kalan 5'i `%1$d%%`, `%1$s%%`, `%1$s%%/h`, `%1$s` ve `Android` — çevrilecek kelime yok.

**Neden mevcut çeviriler silinmedi:** Ölçüm, işin zaten yapılmış olduğunu gösterdi (eksik anahtar yok). Silmek Türkçe dahil her dilde bu ekranları İngilizceye çevirirdi. Politika korundu, içerik korundu.

---

## 5. Doğrulama

| Kontrol | Sonuç |
|---|---|
| Şarj birim testleri | 116 / 116 |
| Kaynak parity testleri | 3 / 3 |
| Dil dosyası doğrulaması | 22/22 temiz — yinelenen isim, bozuk escape, çift `%`, argüman uyumsuzluğu yok |
| CI — Unit Tests | ✅ |
| CI — Build Debug APK | ✅ |
| CI — CodeQL `java-kotlin` | ⚠️ Upstream eklenti çözümlemesinde takılıyor (`foojay-resolver`), bu kodla ilgisiz |

**Cihazda test:** Xiaomi 2412DPC0AG, Android 17 (API 37), kablolu 90 W şarj cihazı. Doğrulama, tanılama kartındaki ham `BatteryManager` değerlerine karşı yapıldı.

---

## 6. Bilinen sınırlar (dürüst liste)

1. **CodeQL `java-kotlin` işi** CodeQL'in kendi autobuild'inde `foojay-resolver-convention:1.0.0` eklentisini çözemiyor. Upstream kaynaklı, bu PR'lar kaynaklı değil; testleri veya APK'yı engellemiyor.
2. **Katalogda bu işten bağımsız boşluklar var:** Japonca, Arapça ve Birmanca dosyaları 7 365 anahtar/dil çiftinde eksik. Bunlar eski birikim; bu PR kapsamı dışında bırakıldı, aksi halde kırmızı build olurdu.
3. **Kök repoya (`D4vidDf/HyperBridge`) PR açılamadı:** Oturumun GitHub token'ı yalnızca fork'a yetkili. Ayrıca fork `v0.5.6` (`c318383`) üzerine kurulu, upstream `master` 12 commit ileride ve 37 dosya çakışıyor — gerçek bir rebase işi gerekiyor. Metin ve bağlantı `UPSTREAM_PR.md` içinde hazır.
4. **Ondalık yüzde bir tahmindir:** Tam sayı kısmı sistemin bildirdiği değer, kesir kısmı kalan yakıt sayacı + akım entegrasyonu. Sistem sayısı değiştiğinde tam sayı da değişir — bu tasarım gereği.

---

## 7. Commit geçmişi

**PR #5 → `master` (`2753692`, merge edildi)**

| Commit | Konu |
|---|---|
| `2f7f615` | Gerçek voltaj eğrisi, ölçülen kapasite, yeniden açılmayan sheet |
| `74edca8` | Voltaj varsayımını kaldır, kapasiteyi genişlet |
| `d5d8aee` | Ham cihaz okumalarını ayarlarda göster |
| `39d08af` | Başka bir uygulamanın adını geçen referansları kaldır |
| `821e424` | Sheet'in yeniden açılması; kullanım sınıfını sor değil ölç |
| `ddef83f` | Kullanım adımından gelen derleme hataları |
| `a7d1d12` | Şarj tarafından düşün: telefonun kendine ayırdığı gücü ölç |
| `da5b44a` | APK'yı indirmeye sunmadan önce doğrula |
| `a168d25` | İmzayı Android'in yaptığı gibi kontrol et |
| `3a7bd5e` | Kurulabilir olsun diye sabit debug anahtarı |
| `4ee35d3` | Zip değil `.apk` teslim et |
| `3f90094` | Yorumda merge commit yerine dal commit'i |
| `12dcb1e` | Ondalıkların her tam yüzdede `.9`'a oturmasını bitir |
| `c78baed` | Jeton yerine kelime göster, her dilde |

**PR #6 → `master` (bu rapor ile)**

| Commit | Konu |
|---|---|
| `c3df2bb` | İstatistik ekranını çevir, kalibrasyon başlığını sıkıştırma |
| `d3d924c` | Çevirmen gelene kadar bu metinler İngilizce kalsın |

---

## 8. İndirme

Merge sonrası `master` build'i `debug-latest` release'ini günceller:

**https://github.com/Ferhatduran55/HyperBridge/releases/download/debug-latest/app-debug.apk**

Sabit debug anahtarıyla imzalı olduğu için önceki build'in üzerine kurulur. `minSdk 35` (Android 15+).
