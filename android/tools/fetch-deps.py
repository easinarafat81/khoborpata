#!/usr/bin/env python3
"""Google login-এর dependency (play-services-auth ও তার transitive) Maven থেকে এনে
android/libs/-এ রাখে। Gradle daemon এই VM-এ ভাঙা বলে manual build-এর জন্য।
তালিকা pinned — resolve-deps.py দিয়ে যাচাই করা (29 Dec 2026)।"""
import pathlib, sys, urllib.request

DEPS = [
    ("androidx.activity", "activity", "1.5.1", "aar"),
    ("androidx.annotation", "annotation", "1.2.0", "jar"),
    ("androidx.annotation", "annotation-experimental", "1.1.0", "aar"),
    ("androidx.arch.core", "core-common", "2.1.0", "jar"),
    ("androidx.arch.core", "core-runtime", "2.1.0", "aar"),
    ("androidx.collection", "collection", "1.1.0", "jar"),
    ("androidx.concurrent", "concurrent-futures", "1.0.0", "jar"),
    ("androidx.core", "core", "1.8.0", "aar"),
    ("androidx.core", "core-ktx", "1.2.0", "aar"),
    ("androidx.customview", "customview", "1.0.0", "aar"),
    ("androidx.fragment", "fragment", "1.5.7", "aar"),
    ("androidx.lifecycle", "lifecycle-common", "2.5.1", "jar"),
    ("androidx.lifecycle", "lifecycle-livedata-core", "2.5.1", "aar"),
    ("androidx.lifecycle", "lifecycle-runtime", "2.5.1", "aar"),
    ("androidx.lifecycle", "lifecycle-viewmodel", "2.5.1", "aar"),
    ("androidx.lifecycle", "lifecycle-viewmodel-savedstate", "2.5.1", "aar"),
    ("androidx.loader", "loader", "1.1.0", "aar"),
    ("androidx.savedstate", "savedstate", "1.2.0", "aar"),
    ("androidx.tracing", "tracing", "1.0.0", "aar"),
    ("androidx.versionedparcelable", "versionedparcelable", "1.1.1", "aar"),
    ("androidx.viewpager", "viewpager", "1.0.0", "aar"),
    ("com.google.android.gms", "play-services-auth", "21.3.0", "aar"),
    ("com.google.android.gms", "play-services-auth-api-phone", "18.0.2", "aar"),
    ("com.google.android.gms", "play-services-auth-base", "18.0.10", "aar"),
    ("com.google.android.gms", "play-services-base", "18.5.0", "aar"),
    ("com.google.android.gms", "play-services-basement", "18.4.0", "aar"),
    ("com.google.android.gms", "play-services-fido", "20.0.1", "aar"),
    ("com.google.android.gms", "play-services-tasks", "18.2.0", "aar"),
    ("com.google.guava", "listenablefuture", "1.0", "jar"),
    ("org.jetbrains.kotlinx", "kotlinx-coroutines-android", "1.6.1", "jar"),
    ("org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm", "1.6.1", "jar"),
]
REPOS = ["https://dl.google.com/dl/android/maven2", "https://repo.maven.apache.org/maven2"]

def main():
    libs = pathlib.Path(__file__).resolve().parent.parent / "libs"
    libs.mkdir(exist_ok=True)
    for g, a, v, ext in DEPS:
        dest = libs / f"{a}-{v}.{ext}"
        if dest.exists() and dest.stat().st_size > 0:
            continue
        path = g.replace(".", "/") + f"/{a}/{v}/{a}-{v}.{ext}"
        ok = False
        for repo in REPOS:
            try:
                print("download", dest.name)
                tmp = dest.with_suffix(dest.suffix + ".part")
                urllib.request.urlretrieve(f"{repo}/{path}", tmp)
                tmp.replace(dest)
                ok = dest.stat().st_size > 0
                if ok:
                    break
            except Exception as e:
                print("  fail", repo, e)
        if not ok:
            print("ERROR: নামানো যায়নি", g, a, v)
            sys.exit(1)
    print("deps ready:", len(DEPS), "->", libs)

if __name__ == "__main__":
    main()
