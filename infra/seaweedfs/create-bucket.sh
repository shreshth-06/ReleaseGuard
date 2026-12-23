#!/bin/sh
set -eu
run() { echo "$1" | weed shell -master=127.0.0.1:9333 -filer=127.0.0.1:8888 2>/dev/null; }
run "s3.bucket.list" | grep -q "$S3_BUCKET" || run "s3.bucket.create -name $S3_BUCKET"
run "s3.bucket.list" | grep -q "$S3_BUCKET" || { echo "Bucket was not created" >&2; exit 1; }
echo "Bucket $S3_BUCKET is ready" 
