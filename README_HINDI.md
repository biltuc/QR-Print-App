# QR Print — Android Customer APK प्रोजेक्ट (QR-Print.apk)

यह पूरा Android Studio + GitHub Actions प्रोजेक्ट है जिससे आप **असली QR-Print.apk** फाइल बना सकते हैं।

## मुख्य फीचर्स (v2.0)
- **Royal Blue & White QR Print App Icon + Adaptive Icon + Splash Screen**: सभी launcher sizes (`mdpi`, `hdpi`, `xhdpi`, `xxhdpi`, `xxxhdpi`) और Android 12+ Splash Screen।
- **Auto-Refresh Fix (Image Editing)**: Photo / ID Card एडिटिंग के दौरान `SwipeRefreshLayout` अपने-आप बंद हो जाता है, इसलिए फोटो को ऊपर-नीचे खींचने, ज़ूम या क्रॉप करने पर पेज रीलोड नहीं होता।
- **Verified Recent Cafes**: केवल सत्यापित QR Print कैफे लिंक ही निजी `SharedPreferences` में सेव होते हैं।
- **Save QR (MediaStore Scoped Storage)**: बिना किसी अतिरिक्त storage permission के हाई-रिज़ॉल्यूशन QR PNG को सीधे `Pictures/QR Print/` में सेव करता है और duplicate फाइल रोकता है।
- **Custom Scheme Support**: `qrprint://<cafe-slug>` से सीधे संबंधित कैफे खुलता है।
- **Offline Banner & Retry**: इंटरनेट न होने पर साफ़ संदेश और Retry बटन।

## तरीका 1: GitHub Actions से QR-Print.apk बनाएं (~2 मिनट)
1. GitHub पर नया repository बनाइए और इस ZIP की सभी फाइलें (सहित `.github/workflows/build-apk.yml`) अपलोड कीजिए।
2. **Actions** टैब में **Build QR-Print.apk** रन होने दीजिए।
3. बिल्ड पूरा होने पर **Artifacts** से **QR-Print.apk** डाउनलोड करें और फोन में इंस्टॉल करें।

## तरीका 2: Android Studio से
1. फोल्डर खोलिए > Gradle Sync होने दीजिए।
2. **Build > Build Bundle(s) / APK(s) > Build APK(s)** दबाइए।
