# GeminiQuad

## APK বানানো (PC ছাড়া)
1. GitHub-এ একটি private repository খুলুন।
2. zip-এর ভেতরের সব ফাইল একই folder structure-এ আপলোড করুন। `.github/workflows/build-apk.yml` বাদ যেন না পড়ে
   (ফোনে লুকানো folder আপলোড না হলে GitHub-এ "Add file > Create new file" দিয়ে ওই path লিখে paste করুন)।
3. Actions > Build APK > Run workflow।
4. সবুজ টিক এলে run খুলে `app-debug` artifact নামান, unzip করুন।
5. `app-debug.apk` খুলে "Install unknown apps" অনুমতি দিন।

## ব্যবহার
- পাশের বক্সে tap: main-এর সাথে swap। Long-press: settings।
- বাম প্রান্তের ‹ বাটন: পাশের বক্স লুকানো বা দেখানো।
