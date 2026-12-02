variable "region" {
  description = "배포할 리전"
  type        = string
  default     = "ap-northeast-2"
}

variable "instance_type" {
  description = "서버 종류. 부하 측정에는 고정 성능인 m5.large를, 평소 시연에는 t3.medium을 쓴다"
  type        = string
  default     = "m5.large"
}

variable "volume_size_gb" {
  description = "서버 디스크 크기(GB). 이미지 빌드와 측정용 데이터가 들어간다"
  type        = number
  default     = 40
}

variable "git_repository" {
  description = "서버가 받아 이미지를 빌드할 저장소"
  type        = string
  default     = "https://github.com/KoSeontae/Waitlist.git"
}

variable "git_ref" {
  description = "배포할 브랜치, 태그 또는 커밋. 결과를 재현하려면 커밋 해시를 쓴다"
  type        = string
  default     = "dev"
}

variable "operator_email" {
  description = "앱이 시작할 때 만들 운영자 계정의 이메일"
  type        = string
}

variable "operator_password" {
  description = "운영자 계정의 암호. 상태 파일에 남으므로 이 프로젝트 전용 값을 쓴다"
  type        = string
  sensitive   = true

  validation {
    condition     = can(regex("^[A-Za-z0-9._-]{12,64}$", var.operator_password))
    error_message = "12-64자의 영문, 숫자, 점, 밑줄, 하이픈만 쓸 수 있습니다."
  }
}

variable "grafana_admin_password" {
  description = "Grafana 관리자 암호. 상태 파일에 남으므로 이 프로젝트 전용 값을 쓴다"
  type        = string
  sensitive   = true

  validation {
    condition     = can(regex("^[A-Za-z0-9._-]{12,64}$", var.grafana_admin_password))
    error_message = "12-64자의 영문, 숫자, 점, 밑줄, 하이픈만 쓸 수 있습니다."
  }
}

variable "http_cidrs" {
  description = "80번 포트로 접속을 허용할 주소 범위. 측정 중에는 내 주소만 허용할 수 있다"
  type        = list(string)
  default     = ["0.0.0.0/0"]
}

variable "max_runtime_hours" {
  description = "서버가 스스로 멈추는 시간. 지우는 것을 잊어도 요금이 계속 나가지 않게 하는 안전장치이며, 0이면 끈다"
  type        = number
  default     = 6
}

variable "loadtest_enabled" {
  description = "true이면 부하를 보내는 k6 전용 서버를 함께 만든다. 앱 서버와 CPU를 나누지 않고 같은 VPC에서 측정하기 위함이다"
  type        = bool
  default     = false
}

variable "loadtest_instance_type" {
  description = "k6 서버 종류. 앱 서버보다 먼저 한계에 닿지 않도록 같은 계열의 고정 성능 서버를 쓴다"
  type        = string
  default     = "c5.large"
}
