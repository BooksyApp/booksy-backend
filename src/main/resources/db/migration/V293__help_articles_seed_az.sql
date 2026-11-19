-- Starter articles, Azerbaijani, published. English and Russian versions are added from the back office.
INSERT INTO help_articles (audience, category, slug, locale, title, body, sort_order, published, updated_by) VALUES
('customer', 'booking', 'rezervasiya-etmek', 'az', $h$Necə rezervasiya edim?$h$, $h$Rezervasiya bir neçə dəqiqəyə tamamlanır, ayrıca tətbiq yükləməyə ehtiyac yoxdur.

## Addımlar

1. Axtarışdan və ya kateqoriyalardan özünüzə uyğun salonu tapın.
2. Salonun səhifəsində lazım olan xidməti seçin. Bir neçə xidmət də seçə bilərsiniz.
3. İstədiyiniz mütəxəssisi seçin, ya da "Fərq etməz" deyin.
4. Sizə sərf edən gün və saatı seçin. Yalnız boş vaxtlar göstərilir.
5. Məlumatlarınızı yoxlayıb rezervasiyanı təsdiqləyin.

## Təsdiq

Rezervasiya tamamlananda təsdiq mesajı alırsınız. Salon vaxtdan əvvəl sizə xatırlatma da göndərə bilər. Bütün rezervasiyalarınızı hesabınızdakı **Fəaliyyət** bölməsində görə bilərsiniz.

## Məsləhət

Vaxtı axşam saatlarında və həftə sonları tez dolur. Planınız bəllidirsə, bir qədər əvvəlcədən yer tutun.$h$, 10, TRUE, 'seed'),
('customer', 'booking', 'rezervasiyani-deyismek', 'az', $h$Rezervasiyanın vaxtını necə dəyişim?$h$, $h$Planınız dəyişibsə, rezervasiyanı yenidən təyin etmək olar.

## Necə edək

1. Hesabınıza daxil olub **Fəaliyyət** bölməsinə keçin.
2. Dəyişmək istədiyiniz rezervasiyanı açın.
3. Yeni gün və saatı seçib təsdiqləyin.

Salonun qaydası dəyişikliyə icazə vermirsə və ya vaxt çox yaxındırsa, bu seçim görünməyə bilər. Bu halda birbaşa salonla əlaqə saxlayın, telefon nömrəsi salonun səhifəsindədir.

## Gecikirəm, nə edim?

Gecikmə olacaqsa, salona əvvəlcədən xəbər verin. Mütəxəssisin növbəti müştərisi gözləyə bilər, ona görə vaxtı birlikdə razılaşdırmaq hər iki tərəf üçün yaxşıdır.$h$, 20, TRUE, 'seed'),
('customer', 'cancellation', 'rezervasiyani-legv-etmek', 'az', $h$Rezervasiyanı necə ləğv edim?$h$, $h$Gələ bilmirsinizsə, rezervasiyanı ləğv edin ki, vaxt başqa müştəriyə qalsın.

## Ləğv etmək

1. **Fəaliyyət** bölməsində rezervasiyanı açın.
2. **Ləğv et** düyməsinə basın və təsdiqləyin.

Ləğv edilən rezervasiya dərhal təqvimdən çıxır və salon xəbər tutur.

## Ləğv qaydası

Hər salon öz ləğv qaydasını təyin edir. Məsələn, vaxta bir neçə saat qalmış ləğv etdikdə haqq tutula bilər. Qayda salonun səhifəsində və rezervasiya zamanı göstərilir, buna görə təsdiq etməzdən əvvəl oxumağınızı tövsiyə edirik.

Əvvəlcədən ödəniş etmisinizsə, geri qaytarma qaydası da həmin qaydaya uyğundur. Sualınız olarsa, **Dəstək** bölməsindən yazın.$h$, 10, TRUE, 'seed'),
('customer', 'payments', 'odenis-nece-isleyir', 'az', $h$Ödəniş necə işləyir?$h$, $h$Əksər hallarda ödənişi xidmətdən sonra salonun özündə edirsiniz. Bəzi salonlar isə rezervasiya zamanı bir hissənin (depozitin) ödənilməsini istəyir.

## Ödəniş üsulları

- **Salonda:** nağd və ya kartla, salonun qəbul etdiyi üsullarla.
- **Onlayn:** salon bunu aktiv edibsə, rezervasiya zamanı kartla ödəyə bilərsiniz. Kart məlumatlarınız bizdə saxlanmır, ödənişi təhlükəsiz ödəniş xidməti emal edir.
- **Hədiyyə kartı və balans:** hesabınızda hədiyyə kartı və ya balans varsa, ondan istifadə edə bilərsiniz.

## Qəbz

Ödənişdən sonra məbləğ rezervasiya tarixçənizdə görünür. Əlavə sualınız varsa və ya məbləğdə uyğunsuzluq görsəniz, əvvəlcə salonla, sonra **Dəstək** vasitəsilə bizimlə əlaqə saxlayın.$h$, 10, TRUE, 'seed'),
('customer', 'account', 'hesab-ve-parol', 'az', $h$Hesab yaratmaq və parolu bərpa etmək$h$, $h$Rezervasiyalarınızı bir yerdə görmək, sevimli salonları saxlamaq və tez rezervasiya etmək üçün hesab açın.

## Qeydiyyat

1. Yuxarıdakı **Daxil ol** düyməsinə basın.
2. E-poçt ünvanınızla qeydiyyatdan keçin və ya mövcud Google hesabınızla daxil olun.
3. E-poçtunuza gələn təsdiq addımını tamamlayın.

## Parolu unutmusunuz?

Giriş səhifəsində **Parolu unutdum** keçidinə basın, e-poçtunuzu yazın. Sizə yeni parol təyin etmək üçün keçid göndərəcəyik. Mesaj bir neçə dəqiqəyə gəlməsə, **Spam** qovluğuna baxın.

## Təhlükəsizlik

Parolunuzu heç kimlə bölüşməyin. booqi əməkdaşları sizdən heç vaxt parol istəmir.$h$, 10, TRUE, 'seed'),
('salon', 'start', 'ilk-addimlar', 'az', $h$booqi-də ilk addımlar$h$, $h$Salonunuz müştərilərə görünməyə hazır olmaq üçün bir neçə əsas addım var. Əsas səhifədəki **Quraşdırma** siyahısı sizi addım-addım aparır.

## Başlanğıc siyahısı

1. **İş saatları.** Salonun hansı günlər və saatlarda işlədiyini yazın.
2. **Xidmətlər.** Hər xidmətin adını, müddətini və qiymətini əlavə edin.
3. **Komanda.** Mütəxəssisləri əlavə edin və hər birinin iş qrafikini təyin edin.
4. **Şəkillər.** Salonun üz qabığı və iş nümunələri müştərinin qərarına ən çox təsir edən hissədir.
5. **Ödəniş məlumatları.** Ödənişləri qəbul etmək üçün hesab məlumatlarınızı daxil edin.
6. **Yayımla.** Hər şey hazır olanda salonu onlayn rezervasiya üçün açın.

## Məsləhət

Əvvəlcə bir neçə əsas xidmətlə başlayın, sonra siyahını genişləndirin. Mükəmməl olmasını gözləməyə ehtiyac yoxdur, istədiyiniz vaxt dəyişə bilərsiniz.$h$, 10, TRUE, 'seed'),
('salon', 'calendar', 'teqvimden-istifade', 'az', $h$Təqvimlə işləmək$h$, $h$Təqvim gündəlik işinizin mərkəzidir: bütün rezervasiyalar, boş vaxtlar və fasilələr burada görünür.

## Rezervasiya əlavə etmək

Boş xanaya basın, müştərini və xidməti seçin. Telefonla və ya salonda yazılan müştərilər üçün bu üsul rahatdır.

## Rezervasiyanı idarə etmək

Rezervasiyaya basdıqda onu təsdiqləyə, vaxtını dəyişə, ləğv edə və ya müştərinin gəlmədiyini qeyd edə bilərsiniz. Xidmət bitəndə ödənişi də buradan rəsmiləşdirmək olar.

## Mütəxəssisə görə baxış

Yuxarıdan hər bir mütəxəssisin təqvimini ayrıca açın və ya hamısını yan-yana görün. Komanda üzvü yalnız özünün təqvimini görə bilər, bu icazəni sahib təyin edir.

## Xarici təqvimlə əlaqə

**İnteqrasiyalar** bölməsindən mütəxəssisin təqvimini Google və ya Apple təqvimində izləmək üçün keçid götürə bilərsiniz.$h$, 10, TRUE, 'seed'),
('salon', 'team', 'komanda-elave-etmek', 'az', $h$Komandaya işçi əlavə etmək$h$, $h$Hər mütəxəssisin öz təqvimi, iş saatları və xidmətləri ola bilər.

## Əlavə etmək

1. **Komanda** bölməsində yeni işçi əlavə edin.
2. Adını, vəzifəsini və şəklini yazın.
3. Hansı xidmətləri göstərdiyini seçin.
4. İş qrafikini təyin edin. Məzuniyyət və istirahət günlərini ayrıca qeyd etmək olar.

## Dəvət və icazələr

İşçini e-poçtla dəvət edin ki, öz təqviminə daxil ola bilsin. İcazələri siz idarə edirsiniz: məsələn, bəzi işçilər bütün təqvimi, qazanc hesabatlarını və ya müştəri bazasını görməsin.

## Xatırlatma

Mütəxəssis müştəriyə yalnız o xidmətlər üçün görünür ki, siz onu həmin xidmətə təyin etmisiniz. Rezervasiyada mütəxəssis görünmürsə, əvvəlcə bunu yoxlayın.$h$, 10, TRUE, 'seed'),
('salon', 'services', 'xidmetler-ve-qiymetler', 'az', $h$Xidmət və qiymətləri qurmaq$h$, $h$Xidmət siyahısı müştərinin gördüyü ilk şeydir. Aydın və qısa olsun.

## Xidmət əlavə etmək

1. **Xidmətlər** bölməsində yeni xidmət yaradın.
2. Ad, qısa təsvir, müddət və qiymət yazın.
3. Xidməti kateqoriyaya salın, məsələn "Saç", "Dırnaq", "Üz".
4. Hansı mütəxəssislərin bu xidməti göstərdiyini seçin.

## Müddət

Müddəti real yazın. Təqvim boş vaxtı bu müddətə görə hesablayır. Çox qısa yazsanız, müştərilər növbə ilə üst-üstə düşə bilər.

## Qiymət

Qiyməti dəyişdikdə yeni rezervasiyalara tətbiq olunur, əvvəlki rezervasiyaların qiyməti dəyişmir. Mütəxəssisə görə fərqli qiymət lazımdırsa, bunu xidmətin parametrlərindən təyin edə bilərsiniz.$h$, 10, TRUE, 'seed'),
('salon', 'payments', 'odenisler-ve-qebzler', 'az', $h$Ödənişlər və qəbzlər$h$, $h$Xidmət bitəndən sonra ödənişi təqvimdən və ya kassa bölməsindən rəsmiləşdirə bilərsiniz.

## Ödənişi qeyd etmək

Rezervasiyanı açın, ödəniş üsulunu seçin (nağd, kart və s.), lazım gələrsə, çay pulu və ya endirim əlavə edin. Satış hesabatlarda avtomatik görünür.

## Onlayn ödəniş və depozit

Onlayn ödənişi aktiv etsəniz, müştəri rezervasiya zamanı kartla ödəyə və ya depozit qoya bilər. Vəsait ödəniş xidməti vasitəsilə hesabınıza köçürülür. Bunun üçün ödəniş məlumatlarınızı düzgün doldurmalısınız.

## Hesabatlar

**Hesabatlar** bölməsində günlük və aylıq gəliri, ödəniş üsullarına və mütəxəssislərə görə bölgünü izləyin. Məlumatları CSV formatında endirmək də mümkündür.

Ödənişlə bağlı sualınız olarsa, **Dəstək** vasitəsilə yazın.$h$, 10, TRUE, 'seed'),
('salon', 'promotions', 'endirim-ve-teklifler', 'az', $h$Endirim və təkliflər$h$, $h$Boş vaxtları doldurmaq və yeni müştəri cəlb etmək üçün endirim və xüsusi təkliflərdən istifadə edin.

## Növlər

- **Sakit saatlara endirim.** Müştərilərin az gəldiyi saatlarda xüsusi qiymət təyin edin.
- **Son dəqiqə təklifi.** Boş qalan vaxt yaxınlaşanda endirim verin.
- **Hədiyyə kartları və abunəliklər.** Daimi müştərilərlə əlaqəni möhkəmləndirin.

## Necə qurmaq olar

**Endirimlər** bölməsində təklifin növünü seçin, hansı xidmətlərə və hansı gün-saatlara aid olduğunu təyin edin, müddətini yazın. Təklif salonun səhifəsində müştəriyə göstərilir.

## Məsləhət

Endirimi bütün həftəyə yaymayın, yalnız həqiqətən boş qalan saatlara tətbiq edin. Beləcə qazancınız qorunur, təqvim isə dolur.$h$, 10, TRUE, 'seed'),
('salon', 'campaigns', 'kampaniya-gondermek', 'az', $h$Müştərilərə kampaniya göndərmək$h$, $h$Kampaniya vasitəsilə mövcud müştərilərinizə e-poçt və ya SMS ilə xəbər göndərə bilərsiniz.

## Addımlar

1. **Kampaniyalar** bölməsində yeni kampaniya yaradın.
2. Kimə göndəriləcəyini seçin, məsələn bir müddətdir gəlməyən müştərilər.
3. Mətni yazın. Hazır şablonlardan istifadə etmək olar.
4. Göndərmədən əvvəl sınaq mesajı ilə yoxlayın, sonra göndərin.

## Nəticələr

Kampaniya bitdikdən sonra neçə nəfərin keçidə basdığını və neçə rezervasiya gəldiyini görə bilərsiniz.

## Qaydalar

Mesajı yalnız göndərməyə razılığı olan müştərilərə göndərin. Müştəri abunəlikdən çıxmaq istəyirsə, bu seçim mesajda mövcuddur və onun seçimi avtomatik nəzərə alınır.

Qısa, aydın və bir məqsədli mesajlar daha yaxşı nəticə verir.$h$, 10, TRUE, 'seed')
ON CONFLICT (slug, locale) DO NOTHING;
