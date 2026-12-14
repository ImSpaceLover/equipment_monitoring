"""Start the ml-twin service: REST API (port 8085) + Kafka consumer; models are trained at startup if missing."""
import logging

import uvicorn

from . import config


def main() -> None:
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    logging.getLogger("aiokafka").setLevel(logging.WARNING)
    uvicorn.run("mltwin.api:app", host="0.0.0.0", port=config.PORT, log_level="info", access_log=False)


if __name__ == "__main__":
    main()
