# MCServer 빌드와 아키텍처

Minecraft 26.3의 Purpur #2662 소스에서 시작합니다. 상위 커밋, LuckPerms 다운로드 주소와 해시는 [기준 버전](../deployment/manifests/upstream.json)에 있습니다. 운영에 사용할 JDK와 Zig는 별도로 준비합니다.

## 빌드

JDK 25와 Git을 준비하고 Git 저장소 루트에서 실행합니다. Windows에서는 ./gradlew 대신 .\gradlew.bat를 사용합니다. 첫 실행은 상위 소스와 라이브러리를 다운로드하고 패치를 적용하므로 시간이 걸립니다.

```sh
./gradlew applyAllPatches
./gradlew :purpur-server:createPaperclipJar
```

Java 전용 빌드에는 Zig가 필요 없습니다. ARM64 Linux 패키지는 Zig 0.15.2를 PATH에 추가한 후 다음 작업으로 생성합니다.

```sh
./gradlew assembleMcServer --no-configuration-cache
python3 deployment/scripts/stage-luckperms.py build/mcserver
```

- build/mcserver 디렉터리에서 server.jar, libmc_native.so, mcserver.yml과 plugins/LuckPerms.jar를 확인합니다. 이미 설치한 JAR은 설치 스크립트가 덮어쓰지 않습니다.
- 개발 PC용 라이브러리는 별도 작업인 ./gradlew buildNative로 만듭니다. Windows에서는 native/zig-out/bin/mc_native.dll이 생성됩니다.
- 서버를 기동하려면 [Minecraft EULA](https://www.minecraft.net/eula)를 직접 검토하고 동의해야 합니다. 배포 파일에는 동의 설정을 포함하지 않습니다. 최초 기동에는 인터넷 연결이 필요합니다.
- 운영 전에 [호환성 검사](compatibility.md)와 [복구 절차](recovery.md)를 따릅니다. 테스트 서버 설정, 테스트 플러그인, 테스트 월드를 운영에 복사하지 않습니다.

## 경계

```text
client -> Purpur network -> Bukkit/Paper plugins -> tick and world
                                                      |
                                            PalettedContainer.pack
                                             /                 \
                                  existing copy/zero       repack only
                                                              |
                                                   NativeEngine.repack
                                                      /             \
                                                Java original      FFM
                                                                     |
                                                               Zig batch
```

Paper와 Purpur의 기존 이벤트 순서, 권한 판정, 스케줄러, 월드 형식을 유지합니다. Purpur의 플러그인 활성화가 끝나면 서버가 접속을 받기 전에 필수 플러그인을 검사합니다. 독립 엔진이나 별도 JVM 호환 서버는 없습니다.

## 상위 버전 갱신

1. 별도 브랜치에서 상위 변경을 병합하고 gradle.properties의 paperCommit과 기준 버전을 함께 검토합니다.
2. purpur-server의 minecraft-patches/features/0022와 paper-patches/features/0005가 실제 수신 지점에 적용되는지 확인합니다. 브랜드와 호환 ID는 빌드 패치와 ServerBuildInfoImpl 파일 패치에 있습니다.
3. applyAllPatches를 다시 실행합니다. 생성 경로인 paper-server와 purpur-server/src/minecraft만 고쳐서는 변경이 유지되지 않습니다.
4. Java 단독 검증부터 다시 진행합니다. 이전 릴리스의 네이티브 활성화 승인을 재사용하지 않습니다.

기존 테스트 클라이언트는 26.3 프로토콜 777에 고정됩니다. 다른 Minecraft 버전에서는 별도 검증이 필요합니다.
