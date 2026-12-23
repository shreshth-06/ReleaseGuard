FROM python:3.14-slim@sha256:f184ac0582d6fbb935f7398493e0e2dc0a378afb0ee0ce9fe9cf42529e419f76
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 OMP_NUM_THREADS=1 OPENBLAS_NUM_THREADS=1
RUN useradd --system --uid 10001 --no-create-home releaseguard
WORKDIR /app
COPY services/qa-intelligence/requirements.txt services/qa-intelligence/constraints.txt ./
RUN pip install --no-cache-dir -r requirements.txt -c constraints.txt
COPY services/qa-intelligence/app app
COPY services/qa-intelligence/models models
USER 10001
CMD ["uvicorn","app.main:app","--host","0.0.0.0","--port","8000","--no-access-log"]
