# lami vpn

تطبيق Android لـ VPN باللغة العربية (RTL) مع قارئ و محرر ومصدّر لملفات `.bdnet`، ومزود بلوغو **ساروت تيحل قفل لباب**.

## المميزات
- استيراد وتصدير ملفات `.bdnet` (مدمج مع `abdo New.bdnet`)
- دعم إعدادات `SSL/TLS` (`TLS 1.3` / `TLS 1.2`)، `SNI / Bug Host`، `Allow Insecure`، `Host Resolve`، `Payload` و`Custom DNS`
- خدمة Android `VpnService` حقيقية مع `LocalTlsTunnelProxy` وعدادات الرفع/التحميل وlatency وسجل الاتصال المباشر
- واجهة RTL حديثة بثلاث تبويبات: **الرئيسية**، **الكونفيج**، **السجل**

## ملاحظة مهمة حول `abdo New.bdnet`
ملف `abdo New.bdnet` المدمج كيحتوي على إعدادات `SNI: www.instagram.com` و`TLS 1.3` مع `isAutoSelect: true` بدون `host` أو `port` ديال السيرفر. باش يشتغل الاتصال خاصك تدخل عنوان السيرفر والمنفذ ديالك فتبويب **الكونفيج**.

## التحميل
تقدر تحمّل ملف `lami-vpn.apk` مباشرة من صفحة **Releases**.
