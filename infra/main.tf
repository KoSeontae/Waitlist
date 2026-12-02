# 서버 1대(앱, PostgreSQL, Prometheus, Grafana)와 그에 필요한 최소한의 네트워크·권한.
# 접속은 SSH 없이 Session Manager로 하고, 서버 밖으로 여는 포트는 80 하나뿐이다.

data "aws_availability_zones" "available" {
  state = "available"
}

# 최신 Amazon Linux 2023
data "aws_ssm_parameter" "ami" {
  name = "/aws/service/ami-amazon-linux-latest/al2023-ami-kernel-default-x86_64"
}

locals {
  name = "waitlist"

  # Docker Compose 플러그인. 받은 파일이 아래 해시와 다르면 설치를 멈춘다
  compose_version = "v5.8.1"
  compose_sha256  = "cf2713394ca63900da5d00e0be12045634cea93a504e1ab2f2ae24eed7f2d359"

  # Docker Buildx 플러그인. Compose가 이미지를 빌드할 때 필요하다(Amazon Linux 기본 설치에는 없다)
  buildx_version = "v0.39.1"
  buildx_sha256  = "903090816da68f8bc1a2ff5346dd163a5adacfce4548d003c75df42cd47a9bf4"
}

# --- 네트워크 ---------------------------------------------------------------

resource "aws_vpc" "main" {
  cidr_block           = "10.20.0.0/16"
  enable_dns_support   = true
  enable_dns_hostnames = true

  tags = { Name = local.name }
}

resource "aws_internet_gateway" "main" {
  vpc_id = aws_vpc.main.id

  tags = { Name = local.name }
}

resource "aws_subnet" "public" {
  vpc_id                  = aws_vpc.main.id
  cidr_block              = "10.20.1.0/24"
  availability_zone       = data.aws_availability_zones.available.names[0]
  map_public_ip_on_launch = true

  tags = { Name = "${local.name}-public" }
}

resource "aws_route_table" "public" {
  vpc_id = aws_vpc.main.id

  route {
    cidr_block = "0.0.0.0/0"
    gateway_id = aws_internet_gateway.main.id
  }

  tags = { Name = "${local.name}-public" }
}

resource "aws_route_table_association" "public" {
  subnet_id      = aws_subnet.public.id
  route_table_id = aws_route_table.public.id
}

resource "aws_security_group" "app" {
  name        = "${local.name}-app"
  description = "waitlist app: HTTP only"
  vpc_id      = aws_vpc.main.id

  tags = { Name = "${local.name}-app" }
}

resource "aws_vpc_security_group_ingress_rule" "http" {
  for_each = toset(var.http_cidrs)

  security_group_id = aws_security_group.app.id
  description       = "HTTP"
  ip_protocol       = "tcp"
  from_port         = 80
  to_port           = 80
  cidr_ipv4         = each.value
}

# 이미지와 패키지를 받아야 하므로 나가는 쪽은 막지 않는다
resource "aws_vpc_security_group_egress_rule" "all" {
  security_group_id = aws_security_group.app.id
  description       = "all outbound"
  ip_protocol       = "-1"
  cidr_ipv4         = "0.0.0.0/0"
}

# --- 비밀 값 ----------------------------------------------------------------
# 서버가 부팅할 때 읽어 간다. JWT 비밀키와 DB 암호는 서버가 직접 만들어 밖으로 나가지 않는다.

resource "aws_ssm_parameter" "operator_password" {
  name  = "/${local.name}/operator-password"
  type  = "SecureString"
  value = var.operator_password
}

resource "aws_ssm_parameter" "grafana_admin_password" {
  name  = "/${local.name}/grafana-admin-password"
  type  = "SecureString"
  value = var.grafana_admin_password
}

# --- 서버 권한 ---------------------------------------------------------------

data "aws_iam_policy_document" "assume_ec2" {
  statement {
    actions = ["sts:AssumeRole"]

    principals {
      type        = "Service"
      identifiers = ["ec2.amazonaws.com"]
    }
  }
}

resource "aws_iam_role" "app" {
  name               = "${local.name}-app"
  assume_role_policy = data.aws_iam_policy_document.assume_ec2.json
}

# Session Manager 접속
resource "aws_iam_role_policy_attachment" "ssm" {
  role       = aws_iam_role.app.name
  policy_arn = "arn:aws:iam::aws:policy/AmazonSSMManagedInstanceCore"
}

data "aws_kms_alias" "ssm" {
  name = "alias/aws/ssm"
}

data "aws_iam_policy_document" "read_secrets" {
  statement {
    actions = ["ssm:GetParameter"]
    resources = [
      aws_ssm_parameter.operator_password.arn,
      aws_ssm_parameter.grafana_admin_password.arn,
    ]
  }

  statement {
    actions   = ["kms:Decrypt"]
    resources = [data.aws_kms_alias.ssm.target_key_arn]
  }
}

resource "aws_iam_role_policy" "read_secrets" {
  name   = "read-secrets"
  role   = aws_iam_role.app.id
  policy = data.aws_iam_policy_document.read_secrets.json
}

resource "aws_iam_instance_profile" "app" {
  name = "${local.name}-app"
  role = aws_iam_role.app.name
}

# --- 서버 -------------------------------------------------------------------

resource "aws_instance" "app" {
  ami                    = data.aws_ssm_parameter.ami.insecure_value
  instance_type          = var.instance_type
  subnet_id              = aws_subnet.public.id
  vpc_security_group_ids = [aws_security_group.app.id]
  iam_instance_profile   = aws_iam_instance_profile.app.name

  # 스스로 종료하면 지워지지 않고 멈춘다(디스크 요금만 남음)
  instance_initiated_shutdown_behavior = "stop"

  # 서버의 메타데이터는 토큰이 있어야 읽히고, 컨테이너에서는 닿지 않는다(홉 1)
  metadata_options {
    http_endpoint               = "enabled"
    http_tokens                 = "required"
    http_put_response_hop_limit = 1
  }

  root_block_device {
    volume_type           = "gp3"
    volume_size           = var.volume_size_gb
    encrypted             = true
    delete_on_termination = true
  }

  user_data = templatefile("${path.module}/user_data.sh.tftpl", {
    git_repository    = var.git_repository
    git_ref           = var.git_ref
    operator_email    = var.operator_email
    max_runtime_hours = var.max_runtime_hours
    compose_version   = local.compose_version
    compose_sha256    = local.compose_sha256
    buildx_version    = local.buildx_version
    buildx_sha256     = local.buildx_sha256
    loadtest_enabled  = var.loadtest_enabled
  })
  user_data_replace_on_change = true

  tags = { Name = local.name }

  depends_on = [
    aws_ssm_parameter.operator_password,
    aws_ssm_parameter.grafana_admin_password,
    aws_iam_role_policy.read_secrets,
    aws_iam_role_policy.publish_jwt_secret,
    aws_iam_role_policy_attachment.ssm,
    aws_route_table_association.public,
  ]
}
