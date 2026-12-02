"""Накладывает страницу KleverVPN на v2rayNG: свой экран становится главным."""
import pathlib
import re
import shutil
import sys

root = pathlib.Path(sys.argv[1])
main = root / "app/src/main"

# 1. Страница
(main / "assets").mkdir(parents=True, exist_ok=True)
shutil.copy("overlay/index.html", main / "assets/index.html")

# 2. Нативный мост (кладём рядом с кодом v2rayNG)
base = next(main.glob("*/com/v2ray/ang"))
dst = base / "klever"
dst.mkdir(exist_ok=True)
shutil.copy("overlay/KleverWebActivity.kt", dst / "KleverWebActivity.kt")

# 3. Манифест: убираем старый лаунчер, добавляем свой
mf = main / "AndroidManifest.xml"
s = mf.read_text(encoding="utf-8")
s = re.sub(r'\s*<category android:name="android.intent.category.LAUNCHER"\s*/>', "", s)

activity = """
        <activity
            android:name="com.v2ray.ang.klever.KleverWebActivity"
            android:exported="true"
            android:label="KleverVPN"
            android:theme="@android:style/Theme.Material.NoActionBar"
            android:configChanges="orientation|screenSize|keyboardHidden">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
"""
assert "</application>" in s, "AndroidManifest.xml: не найден </application>"
s = s.replace("</application>", activity + "    </application>", 1)
mf.write_text(s, encoding="utf-8")
print("overlay applied:", dst)
