#!/usr/bin/env python3
"""Run LIV-160/161 API-057/058 acceptance against the real GitHub test binding."""

import sys

from run_liv153_postman import main


if __name__ == "__main__":
    sys.argv.insert(1, "--tracked-live")
    main()
