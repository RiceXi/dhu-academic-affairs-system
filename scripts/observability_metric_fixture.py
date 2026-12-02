#!/usr/bin/env python3
"""Serve synthetic application metrics for the observability smoke workflow."""

from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Event, Thread


METRICS = {
    8080: """\
# HELP http_server_requests_seconds HTTP server request duration.
# TYPE http_server_requests_seconds histogram
http_server_requests_seconds_bucket{application="campus-core",status="200",uri="/smoke",le="0.05"} 1
http_server_requests_seconds_bucket{application="campus-core",status="200",uri="/smoke",le="0.1"} 1
http_server_requests_seconds_bucket{application="campus-core",status="200",uri="/smoke",le="0.25"} 1
http_server_requests_seconds_bucket{application="campus-core",status="200",uri="/smoke",le="0.5"} 1
http_server_requests_seconds_bucket{application="campus-core",status="200",uri="/smoke",le="1.0"} 1
http_server_requests_seconds_bucket{application="campus-core",status="200",uri="/smoke",le="2.5"} 1
http_server_requests_seconds_bucket{application="campus-core",status="200",uri="/smoke",le="+Inf"} 1
http_server_requests_seconds_count{application="campus-core",status="200",uri="/smoke"} 1
http_server_requests_seconds_sum{application="campus-core",status="200",uri="/smoke"} 0.03
jvm_memory_used_bytes{application="campus-core",area="heap"} 104857600
jvm_memory_max_bytes{application="campus-core",area="heap"} 536870912
hikaricp_connections_pending{application="campus-core"} 0
""",
    8081: """\
# HELP http_server_requests_seconds HTTP server request duration.
# TYPE http_server_requests_seconds histogram
http_server_requests_seconds_bucket{application="enrollment-service",status="200",uri="/smoke",le="0.05"} 1
http_server_requests_seconds_bucket{application="enrollment-service",status="200",uri="/smoke",le="0.1"} 1
http_server_requests_seconds_bucket{application="enrollment-service",status="200",uri="/smoke",le="0.25"} 1
http_server_requests_seconds_bucket{application="enrollment-service",status="200",uri="/smoke",le="0.5"} 1
http_server_requests_seconds_bucket{application="enrollment-service",status="200",uri="/smoke",le="1.0"} 1
http_server_requests_seconds_bucket{application="enrollment-service",status="200",uri="/smoke",le="2.5"} 1
http_server_requests_seconds_bucket{application="enrollment-service",status="200",uri="/smoke",le="+Inf"} 1
http_server_requests_seconds_count{application="enrollment-service",status="200",uri="/smoke"} 1
http_server_requests_seconds_sum{application="enrollment-service",status="200",uri="/smoke"} 0.04
jvm_memory_used_bytes{application="enrollment-service",area="heap"} 67108864
jvm_memory_max_bytes{application="enrollment-service",area="heap"} 536870912
""",
}


def handler_for(metrics):
    class MetricsHandler(BaseHTTPRequestHandler):
        def do_GET(self):
            path = self.path.split("?", 1)[0]
            if path == "/actuator/health":
                payload = b'{"status":"UP"}'
                content_type = "application/json"
            elif path == "/actuator/prometheus":
                payload = metrics.encode("utf-8")
                content_type = "text/plain; version=0.0.4; charset=utf-8"
            else:
                self.send_error(404)
                return

            self.send_response(200)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)

        def log_message(self, message_format, *args):
            print(f"{self.address_string()} - {message_format % args}", flush=True)

    return MetricsHandler


def start_server(port):
    server = ThreadingHTTPServer(("127.0.0.1", port), handler_for(METRICS[port]))
    Thread(target=server.serve_forever, daemon=True).start()
    return server


def main():
    servers = [start_server(port) for port in METRICS]
    stopped = Event()
    try:
        print("observability metric fixtures ready on 127.0.0.1:8080 and :8081", flush=True)
        stopped.wait()
    except KeyboardInterrupt:
        pass
    finally:
        for server in servers:
            server.shutdown()
            server.server_close()


if __name__ == "__main__":
    main()
