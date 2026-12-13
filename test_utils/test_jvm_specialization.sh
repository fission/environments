#!/bin/sh
# Test the local runtime sources against the libraries in each published JDK image.
# Run from the repository root. Only the two runtime images need network access to pull.
set -eu

if [ "$#" -eq 0 ]; then
    for env in jvm jvm-jersey; do
        case "$env" in
            jvm) image=ghcr.io/fission/jvm-env ;;
            jvm-jersey) image=ghcr.io/fission/jvm-jersey-env-25 ;;
        esac
        echo "Testing $env"
        COPYFILE_DISABLE=1 tar cf - -C "$env" src/main/java -C "$PWD" test_utils/test_jvm_specialization.sh |
            docker run --rm -i --network none --entrypoint sh "$image" -ec '
                mkdir /check
                cd /check
                tar xf -
                sh test_utils/test_jvm_specialization.sh "$1"
            ' sh "$env"
    done
    exit 0
fi

# Container script
set -eu
case "$1" in
    jvm)
        jar xf /app.jar BOOT-INF
        cp='BOOT-INF/classes:BOOT-INF/lib/*'
        main=io.fission.Server
        cat > Hello.java <<'JAVA'
package io.fission;
import org.springframework.http.*;
public class Hello implements Function {
    public ResponseEntity<?> call(RequestEntity req, Context ctx) {
        return ResponseEntity.ok("base");
    }
}
JAVA
        ;;
    jvm-jersey)
        cp=/app.jar
        main=io.fission.Main
        cat > Hello.java <<'JAVA'
package io.fission;
import javax.ws.rs.container.ContainerRequestContext;
import javax.ws.rs.core.Response;
public class Hello implements Function<ContainerRequestContext, Response> {
    public Response call(ContainerRequestContext req, Context ctx) {
        return Response.ok("base").build();
    }
}
JAVA
        ;;
esac

javac -proc:none -cp "$cp" -d server src/main/java/io/fission/*.java
javac -proc:none -cp "$cp" -d classes Hello.java
jar cf plain.jar -C classes .
sed -i 's/"base"/"versioned"/' Hello.java
javac -proc:none -cp "$cp" -d classes/META-INF/versions/25 Hello.java
echo "Multi-Release: true" > manifest
jar cfm multi.jar manifest -C classes .
echo broken > invalid.jar

java -Dserver.port=8888 -cp "server:$cp" "$main" >server.log 2>&1 &
pid=$!
trap 'kill "$pid" 2>/dev/null || true' EXIT
url=http://127.0.0.1:8888
for i in $(seq 1 60); do
    if wget -T 1 -S -O /dev/null "$url/" 2>&1 | grep -q HTTP/; then break; fi
    sleep 0.5
done

check() {
    wget -S -T 5 -O /dev/null --header="Content-Type: application/json" \
        --post-data="{\"filepath\":\"/check/$1.jar\",\"functionName\":\"io.fission.Hello\"}" \
        "$url/v2/specialize" 2>status || true
    grep -q "HTTP/.* $2 " status || { cat status server.log; exit 1; }
    actual=$(wget -T 5 -qO - "$url/")
    [ "$actual" = "$3" ] || { echo "$1 returned $actual, expected $3"; exit 1; }
    echo "$1 $2 $actual"
}
check plain 200 base
check multi 200 versioned
# A failed specialization must leave the last working function in place.
check invalid 400 versioned
