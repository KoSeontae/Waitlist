# AWS 배포 (Terraform)

서버 1대에 앱, PostgreSQL, Prometheus, Grafana를 Docker Compose로 올린다. 측정과 시연 때만 만들고 끝나면 지우는 것을 전제로 한다.

| 항목 | 내용 |
|---|---|
| 리전 | 서울(`ap-northeast-2`) |
| 서버 | 기본 `m5.large`(고정 성능, 8GiB). 평소 시연은 `t3.medium` |
| 접속 | SSH 없이 Session Manager. 서버 밖으로 여는 포트는 80뿐 |
| 앱 | 80번 포트(HTTP). Grafana와 Prometheus는 서버 안에서만 열려 포트 포워딩으로 본다 |
| 이미지 | 서버가 소스를 받아 직접 빌드한다(레지스트리 없음) |
| 비용(서울, 온디맨드) | `m5.large` 시간당 약 $0.13(서버, IP, 디스크 합계). 8시간 약 $1 |

## 사용 방법

### 준비
```bash
aws login --profile waitlist
export AWS_PROFILE=waitlist
```

### 만들기
암호는 12-64자의 영문, 숫자, `.`, `_`, `-`만 쓸 수 있다. 이 프로젝트 전용 값을 쓰며, Terraform 상태 파일에 남는다.

```bash
export TF_VAR_operator_email='운영자 이메일'
export TF_VAR_operator_password='운영자 암호'
export TF_VAR_grafana_admin_password='Grafana 암호'
```

```bash
terraform -chdir=infra init
```

```bash
terraform -chdir=infra plan
```

```bash
terraform -chdir=infra apply
```

- 결과를 재현하려면 `-var git_ref=<커밋 해시>`로 배포할 커밋을 고정한다.
- 서버가 켜진 뒤 이미지를 빌드하므로 앱이 응답하기까지 약 10분 걸린다.
- 측정 중에 내 주소만 허용하려면 `-var 'http_cidrs=["내주소/32"]'`를 쓴다.

### 진행 확인과 접속
출력된 `connect_command`로 서버에 접속해 로그를 본다.

```bash
sudo tail -f /var/log/waitlist-bootstrap.log
```

`[waitlist] 준비 완료`가 나오면 `app_url`로 접속한다. Grafana는 출력된 `grafana_tunnel_command`를 실행한 뒤 http://localhost:3000 에서 본다(사용자 `admin`).

### 지우기
측정이 끝나면 반드시 지운다.

```bash
terraform -chdir=infra destroy
```

## 부하 측정용 k6 서버
`-var loadtest_enabled=true`를 주면 k6 전용 서버(`c5.large`, 시간당 약 $0.096)가 같은 서브넷에 함께 만들어진다. 앱 서버와 CPU를 나누지 않고, 인터넷 구간 없이 사설 주소로 부하를 보내기 위함이다.

- 앱 서버가 부팅하면서 만든 JWT 비밀키를 Parameter Store(`/waitlist/jwt-secret`, SecureString)에 올리고, k6 서버가 읽어 토큰을 서명한다.
- k6 서버는 들어오는 포트가 없고, 앱 서버의 80번 포트로만 부하를 보낸다. 접속은 Session Manager다.
- 측정은 [loadtest/README.md](../loadtest/README.md)의 `loadtest/remote-run.sh`로 한다. 끝나면 `destroy`가 두 서버와 비밀키를 함께 지운다.
- 두 서버를 합친 비용은 시간당 약 $0.24다.

## 비용 안전장치
- 서버는 `max_runtime_hours`(기본 6시간) 뒤에 스스로 멈춘다. 멈추면 서버 요금은 끝나지만 디스크 요금(40GB 약 월 $3.7)이 남으므로 `destroy`는 따로 해야 한다.
- 월 예산 알림(AWS Budgets)을 함께 설정해 둔다. 알림은 통지일 뿐 사용을 막지 않는다.
- 만든 뒤에는 `aws ec2 describe-instances`와 콘솔의 Billing에서 남은 자원이 없는지 확인한다.

## 보안
- 80번 포트만 연다. DB, Prometheus, Grafana, 지표는 서버 밖에 공개하지 않는다.
- JWT 비밀키와 DB 암호는 서버가 부팅할 때 만들고, 운영자·Grafana 암호는 Parameter Store(SecureString)에서 읽는다.
- 서버 메타데이터는 토큰이 있어야 읽히며 컨테이너에서는 닿지 않는다.
- HTTPS는 아직 없다. 로그인 정보와 토큰이 암호화되지 않으므로 시연용 임시 서버로만 쓴다.
- Terraform 상태 파일(`terraform.tfstate`)에 암호가 들어 있으니 git에 올리지 않는다(`.gitignore`에 포함).
