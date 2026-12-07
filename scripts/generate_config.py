import argparse, json, os, re
from pathlib import Path
from xml.sax.saxutils import escape
from validate_input import validate

ROOT = Path(__file__).resolve().parents[1]
ap = argparse.ArgumentParser()
ap.add_argument("--url", required=True)
ap.add_argument("--app-name", required=True)
ap.add_argument("--application-id", required=True)
ap.add_argument("--version-name", default="1.0.0")
a = ap.parse_args()
validate(a.url, a.app_name, a.application_id, a.version_name)

# 总后台的远程配置文件地址：configs/<包名>.json，应用每次启动都去这里拉最新配置
repo = os.environ.get("GITHUB_REPOSITORY", "xds4255425-bit/PocketForge")
config_url = f"https://raw.githubusercontent.com/{repo}/main/configs/{a.application_id}.json"

cfg = ROOT / "android/app/src/main/java/dev/pocketforge/shell/GeneratedConfig.kt"
cfg.write_text(
    "package dev.pocketforge.shell\n\n"
    "internal object GeneratedConfig {\n"
    f"    const val START_URL: String = {json.dumps(a.url, ensure_ascii=True)}\n"
    f"    const val CONFIG_URL: String = {json.dumps(config_url, ensure_ascii=True)}\n"
    "}\n", encoding="utf-8"
)
strings = ROOT / "android/app/src/main/res/values/strings.xml"
strings.write_text(
    f'<resources><string name="app_name">{escape(a.app_name)}</string></resources>\n',
    encoding="utf-8"
)
print("Generated app configuration")