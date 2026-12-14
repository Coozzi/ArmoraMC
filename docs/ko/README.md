# ArmoraMC

[English](../../README.md) · **한국어** · [日本語](../ja/README.md) · [简体中文](../zh-CN/README.md) · [繁體中文](../zh-TW/README.md)

**ARM64 Linux에서 Minecraft Java Edition 26.3을 실행하기 위한 실험적인 Purpur 포크입니다.**

Purpur가 월드, 틱 루프, 플러그인을 처리합니다. ArmoraMC는 Java 25 Foreign Function & Memory API를 사용해 ARM NEON에서 Zig로 구현한 4비트 청크 팔레트 패킹을 시험합니다. 네이티브 가속은 기본적으로 **OFF**입니다.

[v0.3.0-alpha 다운로드](https://github.com/Coozzi/ArmoraMC/releases/tag/v0.3.0-alpha) · [설치 안내](INSTALL.md) · [보안](SECURITY.md) · [기여하기](CONTRIBUTING.md) · [ARM64 결과](../benchmark-v03.md)

**v0.3.0-alpha** · Java에서 4비트 청크 섹션을 전용 루프로 읽습니다. [ARM64 가상 머신에서 9회 측정한 결과](../benchmark-v03.md), NEON 사용 시 강제 저장 12회의 소요 시간 중앙값은 OFF보다 7.9% 짧았습니다. 세 회차 중 두 번은 NEON이 더 느려 기본값을 **OFF**로 유지합니다.

[v0.2.0-alpha 측정 결과](../benchmark-v02.md) · ARM64에서 9회 측정한 결과, NATIVE의 저장 시간 중앙값은 ArmoraMC OFF보다 1.4% 짧았고 원본 Purpur보다 3.4% 길었습니다. 강제 저장과 청크 생성을 함께 실행했을 때 두 ArmoraMC 모드의 실효 TPS 중앙값은 모두 12.31이었습니다. 새 배치 API는 별도 실험에만 사용하며 가속 기본값은 **OFF**입니다.

## 알파 버전 사용해 보기

새 테스트 월드를 사용하세요. 이 릴리스는 Java 25를 사용하는 Linux ARM64를 대상으로 합니다. Python 3은 선택 설치 프로그램 및 관리 도구를 사용할 때만 필요합니다. 릴리스 페이지에서 `ArmoraMC-v0.3.0-alpha-linux-arm64.zip`과 `SHA256SUMS`를 다운로드하세요. 다운로드한 디렉터리에서 다음 명령을 실행합니다.

```sh
sha256sum -c SHA256SUMS
unzip ArmoraMC-v0.3.0-alpha-linux-arm64.zip -d armoramc
cd armoramc
java -Xms1G -Xmx2G -jar server.jar --nogui
```

서버는 플러그인 없이 시작할 수 있으며 LuckPerms는 선택 사항입니다. 원한다면 [설치 안내](INSTALL.md)의 선택 설치 절차를 따르세요. 최초 실행 시 Minecraft 의존성을 다운로드합니다. [Minecraft EULA](https://www.minecraft.net/eula)를 검토하고 동의하는 경우에만 수락하세요. 플레이어 접속을 허용하기 전에 [설치 안내](INSTALL.md)를 따르세요.

ArmoraMC의 이전 이름은 MCServer입니다. 콘솔에서 `armoramc native status`를 실행해 가속 상태를 확인하세요. `mcserver.yml` 파일, `mcserver` 콘솔 명령, 권한 노드, 배포 경로는 기존과 호환됩니다.

## 벤치마크 결과

첫 알파 버전에서는 FFM과 버퍼 복사를 포함해 배치당 팔레트 항목 4,096개를 시험했습니다. 측정 시간은 기기에 따라 달랐습니다.

| 플랫폼 | Java | Zig NEON | 시간 변화 |
|---|---:|---:|---:|
| [ARM64 Linux VM](../arm64-vm.md) | 1.785 µs | 1.524 µs | −14.6% |
| [Galaxy A23](../android-a23.md) | 5.473 µs | 6.856 µs | +25.3% |

VM의 강제 저장 테스트에서는 총 저장 시간이 7.4% 증가했고 p99 틱 시간은 7.3% 증가했습니다. 테스트는 CPU 한 개 분량의 시간과 메모리 파일 시스템을 사용했습니다. 이 결과만으로 TPS 향상을 입증할 수 없습니다. 격리된 테스트 외에는 가속을 끄세요.

## 문서

| 안내서 | 주제 |
|---|---|
| [아키텍처](../architecture.md) | Purpur 패치, Java 빌드, Zig 0.15.2, ARM64 패키징 |
| [네이티브 ABI](../native-abi.md) | 메모리 소유권, 검증, 벤치마크 |
| [호환성](../compatibility.md) | LuckPerms, 로그인, 권한, 저장, 재시작 |
| [운영 및 복구](../recovery.md) | 진단, 버전 고정, 롤백 |
| [검증 기록](../validation.md) | 첫 알파 버전의 테스트 결과와 한계 |

## 상위 프로젝트 및 라이선스

ArmoraMC는 [Purpur 빌드 2662](https://github.com/PurpurMC/Purpur/tree/f819952d96ff5fa5304ddcd0a15616a0bfb58174)를 기반으로 한 독립 포크입니다. [ArmoraMC 문제 제보](https://github.com/Coozzi/ArmoraMC/issues). 로그를 공유하기 전에 인증 정보, 플레이어 식별 정보, 비공개 주소를 삭제하세요.

[MIT 라이선스](../../LICENSE), 개별 패치 헤더, [Purpur](https://github.com/PurpurMC/Purpur), [Paper](https://github.com/PaperMC/Paper), [paperweight](https://github.com/PaperMC/paperweight)의 상위 프로젝트 고지를 확인하세요.
