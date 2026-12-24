from .base import Quote, SourceError
from .yahoo import Yahoo
from .nse import NSE
from .google import Google

ALL = {"yahoo": Yahoo, "nse": NSE, "google": Google}
