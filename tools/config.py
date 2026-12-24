"""Settings from the environment or tools/local.cfg (NAME=value lines, ignored by git)."""
import os

_PATH = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'local.cfg')


def setting(name):
    if os.environ.get(name):
        return os.environ[name]
    if os.path.exists(_PATH):
        for line in open(_PATH):
            if line.startswith(name + '='):
                return line.split('=', 1)[1].strip().strip('"\'')
    return None
