FROM python:3.12-slim
WORKDIR /app
COPY requirements.txt download.sh ./
RUN apt-get update && apt-get install -y --no-install-recommends curl ca-certificates \
    && pip install --no-cache-dir -r requirements.txt && sh download.sh
COPY embed.py ./
USER 65534
CMD ["python", "embed.py"]
