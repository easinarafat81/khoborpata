#!/usr/bin/env python3
"""Manual build-এর manifest merge: অ্যাপের AndroidManifest-এর সঙ্গে library
AAR-গুলোর activity/service/provider/receiver/meta-data ও uses-permission
যোগ করে। Gradle/AGP যা করে তার ছোট সংস্করণ — এই project-এর dependency-র
জন্য যথেষ্ট। ব্যবহার: merge-manifest.py <app-manifest> <out> <aar-dir>..."""
import pathlib, sys
import xml.etree.ElementTree as ET

ANDROID = "http://schemas.android.com/apk/res/android"
ET.register_namespace("android", ANDROID)
A = f"{{{ANDROID}}}"

def name_of(el):
    return el.get(f"{A}name") or ""

def main():
    app_path, out_path, aar_dirs = sys.argv[1], sys.argv[2], sys.argv[3:]
    tree = ET.parse(app_path)
    root = tree.getroot()
    root.set("package", "com.khoborpata.app")
    app = root.find("application")
    existing = {(el.tag, name_of(el)) for el in app}
    permissions = {name_of(el) for el in root.findall("uses-permission")}
    for d in aar_dirs:
        manifest = pathlib.Path(d) / "AndroidManifest.xml"
        if not manifest.exists():
            continue
        lib = ET.parse(manifest).getroot()
        for perm in lib.findall("uses-permission"):
            if name_of(perm) not in permissions:
                root.insert(0, perm)
                permissions.add(name_of(perm))
        lib_app = lib.find("application")
        if lib_app is None:
            continue
        # library application attribute (যেমন appComponentFactory) অ্যাপে না থাকলে বসাও
        for k, v in lib_app.attrib.items():
            if k not in app.attrib:
                app.set(k, v)
        for el in lib_app:
            key = (el.tag, name_of(el))
            if key not in existing:
                app.append(el)
                existing.add(key)
    tree.write(out_path, encoding="utf-8", xml_declaration=True)
    print("manifest merged ->", out_path)

if __name__ == "__main__":
    main()
