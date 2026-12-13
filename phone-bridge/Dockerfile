FROM python:3.12-slim
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY server ./server
RUN useradd --create-home bridge && mkdir /data && chown bridge:bridge /data
USER bridge
ENV BRIDGE_DB=/data/bridge.sqlite3
CMD ["sh", "-c", "exec uvicorn server.app:create_app --factory --host 0.0.0.0 --port ${PORT:-8000} --no-access-log"]
