"""Open Minecraft's resource JAR, including when it is nested in a server bundle."""

from contextlib import contextmanager
from io import BytesIO
from zipfile import ZipFile


@contextmanager
def open_vanilla_jar(path):
    with ZipFile(path) as archive:
        version_jar = "META-INF/versions/1.21.1/server-1.21.1.jar"
        if version_jar not in archive.namelist():
            yield archive
            return
        with ZipFile(BytesIO(archive.read(version_jar))) as inner:
            yield inner
