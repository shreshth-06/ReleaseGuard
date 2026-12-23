#!/bin/sh
# Shreshth :: The built-in Write action also permits deletes, so the Worker gets a put-only policy.
set -eu
umask 077
cat > /tmp/s3.json <<EOF
{"identities": [
  {"name": "core",
   "credentials": [{"accessKey": "$S3_CORE_ACCESS_KEY", "secretKey": "$S3_CORE_SECRET_KEY"}],
   "actions": ["Read:$S3_BUCKET", "List:$S3_BUCKET"]},
  {"name": "worker",
   "credentials": [{"accessKey": "$S3_WORKER_ACCESS_KEY", "secretKey": "$S3_WORKER_SECRET_KEY"}],
   "policyNames": ["artifact-put-only"]}
 ],
 "policies": [
  {"name": "artifact-put-only",
   "content": "{\\"Version\\":\\"2012-10-17\\",\\"Statement\\":[{\\"Effect\\":\\"Allow\\",\\"Action\\":[\\"s3:PutObject\\"],\\"Resource\\":[\\"arn:aws:s3:::$S3_BUCKET/*\\"]}]}"}
]}
EOF
exec weed server -dir=/data -ip=127.0.0.1 -ip.bind=127.0.0.1 \
  -volume.max=20 -master.volumeSizeLimitMB=256 -filer \
  -s3 -s3.port=8333 -s3.port.grpc=18333 -s3.ip.bind=0.0.0.0 -s3.config=/tmp/s3.json \
  -s3.iam=false -s3.port.iceberg=0 -s3.port.lance=0 
