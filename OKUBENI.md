# Ayna

Telefonunuzdaki uygulamaları (Netflix, YouTube, beIN, Exxen, Disney+, Tabii, Spotify, Gain, Alfa IPTV, BluTV, HBO Max…)
Android Auto üzerinden aracın ekranında açan, gerektiğinde telefon ekranını da yansıtan kişisel bir uygulama.

## İki çalışma modu

| | Standart mod | Gelişmiş mod (Shizuku) |
|---|---|---|
| Uygulamalar nerede açılır | Telefonda açılır, ekran araca yansıtılır | Doğrudan araç ekranında, telefondan bağımsız |
| Ekranı paylaş izni | Her seferinde gerekir | Gerekmez |
| Araç ekranından dokunma | Yok | Var (Geri düğmesi dahil) |
| Telefon kilitliyken | Durur | Sürer |
| Telefon ekranını kapatma | Yalnızca karartma | Ekran tamamen söner |
| Güncelleme | İndirilir, UnknownAuto ile kurulur | Tek dokunuşla kurulur |

Shizuku çalışıyorsa Ayna kendiliğinden gelişmiş moda geçer; çalışmıyorsa standart modda devam eder.

## Kurulum (bir kez)

1. **APK'yı indirin:** Telefonda tarayıcıdan GitHub'a girin, bu depoda sağdaki **Releases** bölümünden en son
   sürümdeki **Ayna.apk**'yı indirin.
2. **Shizuku'yu başlatın:** Ayarlar → Geliştirici seçenekleri → **Kablosuz hata ayıklama**'yı açın, Shizuku'da **Başlat**.
3. **UnknownAuto ile kurun:** UnknownAuto'da *Load APK* → Ayna.apk → *Install*. Play Protect sorarsa
   *Daha fazla ayrıntı* → *Taramadan yükle*. (Önceki "Araca Yansıt" yüklüyse güncellenir; imza hatası verirse önce onu kaldırın.)
4. **Ayna'yı açın** ve sırayla:
   - **Gelişmiş mod** kartında **Shizuku iznini ver** → *Her zaman izin ver*.
   - **İzinler** kartında **İzin ver** → "Diğer uygulamaların üzerinde göster"i açın.
   - **Uygulamalarım**'da listeyi kontrol edin; **Düzenle** ile ekleyip çıkarabilirsiniz.
5. Android Auto ayarlarında **Bilinmeyen kaynaklar** açık kalmalı (daha önce açtınız).

## Kullanım

- Telefonu araca bağlayın, araç ekranında Android Auto'dan **Ayna**'yı açın.
- Ayna'nın ana ekranında kutucuklara dokunun: uygulama araç ekranında açılır.
- Uygulama açıkken sağ üstte yalnızca küçük bir **Menü** düğmesi durur; ekranın geri kalanı dokunmaya açıktır.
  Menü'ye dokununca düğmeler açılır, bir işlem yapınca ya da 8 saniye sonra kendiliğinden kapanır:
  - **Ana ekran** – Ayna'ya döner (uygulama arka planda çalmaya devam eder, ör. Spotify).
  - **Geri** – uygulamada geri gider.
  - **Ekranı kapat / Ekranı aç** – telefonun ekranını söndürür; araçta görüntü sürer.
  - **Kapat** – açık uygulamayı kapatır.
- Kaydırmak için Menü'yü açıp sağ alttaki **✥** (kaydır) düğmesine basın ve parmağınızı sürükleyin.
- Araç ekranı uygulamalara göre dönmez; dikey çalışan ekranlar (ör. Netflix profil seçimi) ortada düz gösterilir.
- **Telefon Ekranı** kutucuğu, telefonun ekranını olduğu gibi gösterir (telefonda **Ekranı paylaş** gerekir).

### Telefon kilitliyken

Gelişmiş modda bir uygulama araçta açıkken telefonu güç tuşuyla kilitleyebilirsiniz: telefon kilit ekranında ve karanlık
kalır, araçta oynatma sürer. Telefonu kullanmak için güç tuşuna bir kez daha basın. (Kilitlerken telefon ekranı
bir anlığına yanıp sönebilir; bu normaldir.)

## Bilinmesi gerekenler

- Netflix, Disney+, HBO Max, beIN, Exxen, BluTV, Gain ve Tabii içeriklerini kopya korumasıyla oynatır;
  bu uygulamalarda video araç ekranında **siyah** görünebilir. Bu, Android'in kuralıdır ve aşılamaz.
  YouTube, Spotify ve IPTV oynatıcılar sorunsuz çalışır.
- Videoları yalnızca araç park hâlindeyken izleyin.
- Telefon yeniden başlayınca Shizuku durur: Kablosuz hata ayıklamayı açıp Shizuku'da Başlat'a basın.
  Shizuku kapalıyken Ayna standart modda çalışır.

## Güncellemeler

Her derlemede GitHub yeni bir **sürüm (Release)** yayınlar. Ayna'daki **Güncelleme** kartı yeni sürümü bulur:
Shizuku bağlıysa tek dokunuşla kurar, değilse APK'yı İndirilenler'e indirir (UnknownAuto ile kurulur).
Bunun için depo **Public** olmalı (Settings → Danger Zone → Change visibility).
