# Araca Yansıt

Samsung telefonunuzun ekranını Android Auto üzerinden Suzuki Vitara'nın 9" multimedya ekranına yansıtan küçük bir uygulama.

## Nasıl çalışır?

Suzuki'nin ekranı yalnızca Android Auto (ve CarPlay) konuşur; doğrudan "ekran yansıtma" (Miracast vb.) desteklemez.
Bu uygulama Android Auto'ya kendini bir **navigasyon uygulaması** olarak tanıtır. Android Auto yalnızca navigasyon uygulamalarına
araç ekranına serbestçe çizim yapma izni verir. Uygulama telefon ekranını yakalar ve bu alana çizer.

## 1) APK'yı derleyin (iki yoldan biri)

**A. Android Studio ile (önerilen)**
1. Bilgisayara Android Studio'yu kurun: https://developer.android.com/studio
2. `File > Open` ile bu klasörü (`AracaYansit`) açın, Gradle senkronizasyonunun bitmesini bekleyin.
   Android Studio Gradle/AGP sürümünü güncellemeyi önerirse kabul edebilirsiniz.
3. Telefonda Geliştirici seçenekleri ve USB hata ayıklamayı açın (aşağıya bakın), telefonu USB ile bağlayın.
4. Yeşil ▶ (Run) düğmesine basın. Uygulama telefona kurulur.
   Ya da `Build > Build App Bundle(s) / APK(s) > Build APK(s)` ile `app-debug.apk` dosyasını alıp telefona kopyalayın.

**B. GitHub ile (bilgisayara bir şey kurmadan)**
GitHub'ın arayüzü İngilizcedir; düğme adları aşağıda İngilizce yazıldı.

1. **Hesap açın:** https://github.com/signup adresinden ücretsiz hesap oluşturun (zaten varsa giriş yapın).
2. **Depo oluşturun:** Sağ üstteki **+** → **New repository**. *Repository name* kısmına `AracaYansit` yazın,
   **Private** seçin, başka hiçbir kutuyu işaretlemeyin → **Create repository**.
3. **Zip'i açın:** `AracaYansit.zip` dosyasını bilgisayarda bir klasöre çıkarın.
4. **Dosyaları yükleyin:** Yeni deponun sayfasında **uploading an existing file** bağlantısına tıklayın.
   Çıkardığınız `AracaYansit` klasörünün **içindekileri** (klasörün kendisini değil) seçip sayfaya sürükleyin:
   `app`, `gradle`, `.github` klasörleri ve `build.gradle.kts`, `settings.gradle.kts`, `gradle.properties`,
   `gradlew`, `gradlew.bat`, `OKUBENI.md`, `.gitignore` dosyaları.
   - Mac'te nokta ile başlayan `.github` klasörü gizlidir; Finder'da **Cmd + Shift + .** ile görünür yapın.
   - Yükleme bitince sayfanın altındaki **Commit changes** düğmesine basın.
5. **Derlemeyi izleyin:** Deponun üst menüsünden **Actions** sekmesine geçin. "APK Derle" işi kendiliğinden başlar
   (sarı daire = çalışıyor). 3–6 dakika sonra yeşil ✓ olur.
   - Actions'ta hiçbir iş yoksa `.github` klasörü yüklenmemiştir: **Add file → Create new file** deyip dosya adına
     `.github/workflows/build.yml` yazın, bu klasördeki aynı adlı dosyanın içeriğini yapıştırıp **Commit changes**'e basın.
   - Kırmızı ✗ çıkarsa iş adına tıklayıp hata metnini kopyalayın ve düzeltme için paylaşın.
6. **APK'yı indirin:** Yeşil ✓ olan işe tıklayın, sayfanın altındaki **Artifacts** bölümünde **AracaYansit-apk**'ya
   tıklayın. Bir zip iner; içinde `app-debug.apk` vardır. (Bunu telefondan GitHub'a girip doğrudan da yapabilirsiniz.)
7. **Telefona kurun:** Zip'i telefonda **Dosyalarım** uygulamasıyla açıp `app-debug.apk`'ya dokunun.
   "Bilinmeyen uygulamaları yükle" izni sorulursa **Ayarlar**'a gidip izni verin, sonra **Yükle**.
   Play Koruma uyarı verirse **Daha fazla ayrıntı → Yine de yükle** deyin (kendi derlediğiniz uygulama mağazada olmadığı için uyarır).

Kodda değişiklik yaptığınızda dosyayı GitHub'a yeniden yüklemeniz yeterli; yeni APK kendiliğinden derlenir.

## 2) Telefonda Android Auto geliştirici modunu açın (bir kez)

Play Store dışından kurulan Android Auto uygulamaları ancak bu ayarla görünür:

1. **Ayarlar > Bağlı cihazlar > Android Auto** bölümünü açın.
2. En alttaki **Sürüm** satırına art arda ~10 kez dokunun ve geliştirici modunu onaylayın.
3. Sağ üstteki **⋮** menüsünden **Geliştirici ayarları**'nı açın.
4. **Bilinmeyen kaynaklar** kutusunu işaretleyin.
5. (Gerekirse) Android Auto ayarlarında **Başlatıcıyı özelleştir** bölümünden "Araca Yansıt"ın görünür olduğunu kontrol edin.

## 3) Kullanım

1. Telefonu araca bağlayın (kablosuz Android Auto ya da USB).
2. Telefonda **Araca Yansıt**'ı açıp **BAŞLAT**'a dokunun ve **Tüm ekranı paylaş** seçeneğini onaylayın.
3. Araç ekranında Android Auto uygulama listesinden **Araca Yansıt**'ı açın. Telefon ekranınız görünür.
4. Durdurmak için araç ekranındaki **Durdur** düğmesini, telefondaki **DURDUR** düğmesini ya da bildirimdeki **Durdur**'u kullanın.

## Bilinen sınırlar

- **Dokunmatik kontrol yok:** Araç ekranı yalnızca görüntüyü gösterir, telefonu telefondan kullanırsınız.
- **Her seferinde izin:** Android güvenlik gereği "ekranı paylaş" iznini her başlatmada yeniden ister.
- **Dikey ekran:** Telefon dikeyken görüntünün sağında ve solunda siyah boşluk kalır. Telefonu yatay çevirince ekran neredeyse tamamen dolar.
- **Görüntü tam renklidir:** Telefon ekranı araca olduğu gibi, renkli aktarılır.
- **Korumalı içerik:** Netflix, banka uygulamaları vb. siyah görünür (uygulamaların kendi koruması).
- **Kilit ekranı:** Telefon kilitlenirse Android yansıtmayı durdurabilir.
- **Android Auto güncellemeleri:** Google ileride mağaza dışı uygulamalara yeni kısıtlamalar getirebilir.
- **Güvenlik:** Sürüş sırasında video veya telefon içeriğine bakmak dikkat dağıtır ve trafik kurallarına aykırı olabilir.
  Uygulamayı park halindeyken kullanın.

## Dosyalar

- `MirrorManager.kt`: Ekran yakalama ile araç ekranına çizim arasındaki köprü
- `MirrorService.kt`: Ekran yakalama iznini tutan ön plan hizmeti ve bildirimi
- `MainActivity.kt`: Telefondaki BAŞLAT/DURDUR ekranı
- `car/CarMirrorService.kt`, `car/MirrorScreen.kt`: Android Auto tarafı

## Güncellemeler (uygulama içinden)

Her derlemede GitHub otomatik olarak yeni bir **sürüm (Release)** yayınlar. Uygulamadaki
**GÜNCELLEMELERİ DENETLE** düğmesi yeni sürümü görürse **İNDİR VE KUR**'a dönüşür; dokununca APK iner ve kurulum penceresi açılır.

Bunun çalışması için bir kez yapılacaklar:
1. Depo **Public** olmalı (Settings → General → en alttaki *Danger Zone* → *Change visibility*).
2. **KEYSTORE_BASE64** adlı secret eklenmeli (Settings → Secrets and variables → Actions → *New repository secret*),
   değeri `KEYSTORE_BASE64.txt` dosyasının içeriği. Bu dosyayı kaybetmeyin: kaybolursa güncellemeler üst üste kurulamaz.
3. Eski (ilk) sürüm farklı bir anahtarla imzalandığı için bir kez kaldırılıp yeni sürüm elle kurulmalı.

Güncellemeleri Claude doğrudan bu depoya gönderir; GitHub yeni sürümü derleyip yayınlar.
Birkaç dakika sonra uygulamadaki düğme yeni sürümü gösterir.

## Gelişmiş özellikler (Shizuku gerekir)

Shizuku çalışırken uygulamadaki **SHIZUKU İZNİ VER** düğmesiyle bir kez izin verin.

- **Telefon ekranını kapat:** Telefonun ekranı söner, araçta görüntü sürer. Araçtaki **Ekranı aç** ile geri açılır.
  Güç tuşuna basmayın: telefon gerçekten kilitlenir ve görüntü durur.
- **Harita penceresi:** Araçtaki **Harita** düğmesi Google Haritalar'ı küçük bir pencerede açar.
  Sağ alttaki kaydırma (✥) düğmesine basınca sürükleyerek taşıyıp iki parmakla boyutlandırabilirsiniz.
  **Haritayı kullan** modunda sürükleme haritayı kaydırır, iki parmak yakınlaştırır, dokunuşlar haritaya gider.
- **Güncelleme:** İNDİR VE KUR, Shizuku bağlıysa uygulamayı Android Auto'nun kabul ettiği şekilde kurar.
