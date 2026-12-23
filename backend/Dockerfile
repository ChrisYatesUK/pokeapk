FROM python:3.12-slim-bookworm
ENV PLAYWRIGHT_BROWSERS_PATH=/ms-playwright
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt && python -m playwright install --with-deps chromium && chmod -R a+rX /ms-playwright
RUN useradd --create-home --uid 10001 cardlens
COPY server.py chromium_fetch.py ./
USER cardlens
ENV HOME=/home/cardlens
EXPOSE 8080
CMD ["python", "server.py"]
