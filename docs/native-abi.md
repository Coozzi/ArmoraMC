# Zig 가속 계약

[공개 헤더](../native/include/mc_native.h)의 ABI는 1입니다. 64비트 little-endian 프로세스에서 일반 Java FFM 호출을 사용합니다. 입력은 서로 겹치지 않는 정렬된 uint32_t 4,096개, 출력은 uint64_t 256개입니다. 워드 안에서 낮은 위치부터 인덱스 16개를 4비트씩 저장합니다. 0부터 15까지 순서대로 입력하면 첫 워드는 0xfedcba9876543210입니다.

| 코드 | 의미 |
|---|---|
| 0 | 전체 출력 유효 |
| -1 | 입력 포인터 또는 길이 오류 |
| -2 | 출력 포인터 또는 길이 오류 |
| -3 | 0~15 범위를 벗어난 값 |
| -4 | 요청한 NEON 구현 사용 불가 |

실패 시 출력 버퍼를 읽지 않습니다. Zig는 호출 이후 포인터를 보관하지 않습니다. 작업 스레드는 호출 동안 전용 버퍼 한 쌍을 빌립니다. 동시 사용 상한은 JVM 가용 프로세서 수와 32 중 작은 값이며 쌍당 18,432바이트입니다. 부족하면 기다리지 않고 Java로 처리합니다. 출력은 새로운 Java 배열에 복사합니다.

- OFF는 라이브러리를 열지 않습니다.
- SHADOW는 모든 대상 호출에서 기존 Java 결과를 사용합니다. 단어 하나라도 다르면 심각 오류를 기록하고 해당 프로세스에서 가속을 중단합니다.
- NATIVE는 시작 시 자체 검사를 통과한 뒤 Zig 결과를 사용합니다. 이 모드에서는 매 호출을 Java와 대조하지 않습니다. 탐지되지 않은 계산 오류가 저장 데이터에 영향을 줄 수 있으므로 승인 전에는 사용하지 않습니다.
- 로딩 실패, ABI 오류, 호출 오류는 Java로 복귀합니다. 이미 실행 중인 프로세스에 라이브러리를 교체하지 않습니다. 메모리 접근 위반은 프로세스를 종료시킬 수 있습니다.

## 시험과 측정

```sh
cd native
zig build test -Doptimize=ReleaseFast
zig build -Dtarget=aarch64-linux-gnu -Doptimize=ReleaseFast --prefix zig-out/linux
zig build-lib src/root.zig -dynamic -O ReleaseFast -target aarch64-linux-gnu -femit-asm=zig-out/neon.s -fno-emit-bin
```

ARM64 실기에서 준비된 릴리스와 격리된 SHADOW 픽스처를 사용합니다. 서버를 정지하고 테스트 도구가 있는 저장소 루트로 돌아갑니다.

```sh
python3 tools/mcserver --instance /srv/mcserver/releases/candidate native benchmark
python3 tools/benchmark/replay.py /srv/mcserver-tests/shadow
```

1. 생성된 어셈블리의 NEON 경로에서 벡터 명령을 확인합니다. QEMU는 기능 확인에만 사용합니다.
2. Java의 실제 SimpleBitStorage를 기준으로 경계값과 고정 시드 1만 건, 왕복 변환, 동시 실행을 검증합니다.
3. Java, Zig scalar, Zig NEON 각각 3개 독립 JVM에서 1초 준비 구간 5회, 1초 측정 구간 10회를 실행합니다. 복사를 포함한 배치당 중앙값을 비교합니다. NEON은 Java보다 10% 이상 빠르고 scalar보다 빨라야 합니다.
4. 동일한 테스트 월드 복사본에서 OFF와 NATIVE를 각각 3회 실행합니다. 120틱 동안 12회 저장과 flush를 수행합니다. 네이티브 호출이 실제로 발생해야 하고 총 저장 시간 중앙값이 단축되며 틱 p99 중앙값 악화가 2% 이하여야 합니다.
5. 실제 부하에서 spark로 CPU, 힙, GC, MSPT, TPS 및 저장 병목을 확인합니다. 합성 테스트만으로 실서비스 처리량을 보장하지 않습니다. 기준을 놓치거나 증거가 부족하면 OFF를 유지합니다.
