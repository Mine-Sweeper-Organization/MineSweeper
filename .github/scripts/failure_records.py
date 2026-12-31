"""不合格だったテストの記録(録画、画面の構成など)を、読める名前でまとめる。
画面の構成は、画像を開かなくても調べられるようにログにも出す。
使い方: failure_records.py <書き出した添付のフォルダ> <出力先フォルダ>"""
import json, pathlib, re, shutil, sys

src, out = map(pathlib.Path, sys.argv[1:3])
LOG_LINES = 200
for test in json.loads((src / "manifest.json").read_text()):
    seen = set()
    for a in test["attachments"]:
        name, file = a["suggestedHumanReadableName"], src / a["exportedFileName"]
        if re.match(r"(modern|retro)-\d-[a-z]+", name):
            continue  # テストが自分で撮った画面(contact_sheet.py でまとめる)
        data = file.read_bytes()
        if data in seen:
            continue
        seen.add(data)
        # 「名前_0_長い ID.拡張子」から ID を除き、ファイル名に使えない文字を置き換える
        stem = re.sub(r"_\d+_[0-9A-F-]{36}.*$", "", name)
        stem = re.sub(r'[\\/:*?"<>|`\s]+', "_", stem.removesuffix(file.suffix)).strip("_")
        folder = out / re.sub(r"[^\w-]+", "_", test["testIdentifier"]).strip("_")
        folder.mkdir(parents=True, exist_ok=True)
        target = folder / f"{stem}{file.suffix}"
        number = 2
        while target.exists():
            target = folder / f"{stem}-{number}{file.suffix}"
            number += 1
        shutil.copy(file, target)
        print(target)
        if name.startswith("App UI hierarchy"):
            print("\n".join(data.decode("utf-8", "replace").splitlines()[:LOG_LINES]))
