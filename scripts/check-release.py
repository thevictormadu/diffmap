"""Checks the ZIP that would be uploaded: its ID, version and change notes, and that the C# part is inside."""
import io
import re
import xml.etree.ElementTree as ET
from pathlib import Path
from zipfile import ZipFile

version = re.search(r"^pluginVersion *= *(\S+)", Path("gradle.properties").read_text(), re.M).group(1)
archive = Path(f"build/distributions/diffmap-{version}.zip")
if not archive.exists():
    raise SystemExit(f"{archive} was not built")

with ZipFile(archive) as bundle:
    names = set(bundle.namelist())
    # A build without Rider leaves C# out without failing.
    for needed in (f"diffmap/lib/diffmap-{version}-rider.jar", "diffmap/dotnet/DiffMap.CSharp.dll"):
        if needed not in names:
            raise SystemExit(f"{needed} is missing, so C# would not work")
    jar = bundle.read(f"diffmap/lib/diffmap-{version}.jar")
with ZipFile(io.BytesIO(jar)) as plugin:
    descriptor = ET.fromstring(plugin.read("META-INF/plugin.xml"))

if descriptor.findtext("id") != "dev.diffmap":
    raise SystemExit("Unexpected plugin ID")
if descriptor.findtext("version") != version:
    raise SystemExit(f"The packaged version is not {version}")
if f"<b>{version}</b>" not in descriptor.findtext("change-notes", ""):
    raise SystemExit(f"The change notes in plugin.xml do not mention {version}")
print(f"{archive.name} is ready")
