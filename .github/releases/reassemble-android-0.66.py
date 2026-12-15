from pathlib import Path
import hashlib
import json
import os

payload = Path('.github/releases/payload')
stage = Path(os.environ['RELEASE_DIR'])
stage.mkdir(parents=True, exist_ok=True)
metadata = json.loads(Path('.github/releases/android-0.66.json').read_text())
for name, spec in metadata.items():
    data = b''.join((payload / part['name']).read_bytes() for part in spec['parts'])
    assert len(data) == spec['size'], name
    digest = hashlib.sha256(data).hexdigest()
    assert digest == spec['sha256'], name
    (stage / name).write_bytes(data)
    (stage / (name + '.sha256')).write_text(f'{digest}  {name}\n')
