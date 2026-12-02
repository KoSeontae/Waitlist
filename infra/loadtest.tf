# 부하 측정용 k6 서버. loadtest_enabled = true일 때만 만들어진다.
# 앱 서버와 같은 서브넷에 두어 인터넷 구간과 CPU 경쟁 없이 측정한다.
# k6가 토큰을 직접 서명할 수 있도록, 앱 서버가 부팅하면서 만든 JWT 비밀키를 Parameter Store에 올린다.

locals {
  loadtest = var.loadtest_enabled ? 1 : 0

  # k6 실행 파일. 받은 파일이 아래 해시와 다르면 설치를 멈춘다
  k6_version = "v2.0.0"
  k6_sha256  = "2ae87d976f6cdba17185bdd980d8819a3a98e9092c6f0638cd58272ecefc8b90"
}

# 값은 앱 서버가 덮어쓴다. 지우기는 Terraform이 하도록 자리만 만들어 둔다
resource "aws_ssm_parameter" "jwt_secret" {
  count = local.loadtest

  name  = "/${local.name}/jwt-secret"
  type  = "SecureString"
  value = "set-by-app-server"

  lifecycle {
    ignore_changes = [value]
  }
}

data "aws_iam_policy_document" "publish_jwt_secret" {
  count = local.loadtest

  statement {
    actions   = ["ssm:PutParameter"]
    resources = [aws_ssm_parameter.jwt_secret[0].arn]
  }

  statement {
    actions   = ["kms:Encrypt"]
    resources = [data.aws_kms_alias.ssm.target_key_arn]
  }
}

resource "aws_iam_role_policy" "publish_jwt_secret" {
  count = local.loadtest

  name   = "publish-jwt-secret"
  role   = aws_iam_role.app.id
  policy = data.aws_iam_policy_document.publish_jwt_secret[0].json
}

# --- k6 서버 -----------------------------------------------------------------

resource "aws_security_group" "k6" {
  count = local.loadtest

  name        = "${local.name}-k6"
  description = "waitlist k6: outbound only"
  vpc_id      = aws_vpc.main.id

  tags = { Name = "${local.name}-k6" }
}

resource "aws_vpc_security_group_egress_rule" "k6_all" {
  count = local.loadtest

  security_group_id = aws_security_group.k6[0].id
  description       = "all outbound"
  ip_protocol       = "-1"
  cidr_ipv4         = "0.0.0.0/0"
}

# http_cidrs를 좁혀도 k6 서버는 앱에 닿아야 한다
resource "aws_vpc_security_group_ingress_rule" "http_from_k6" {
  count = local.loadtest

  security_group_id            = aws_security_group.app.id
  description                  = "HTTP from k6"
  ip_protocol                  = "tcp"
  from_port                    = 80
  to_port                      = 80
  referenced_security_group_id = aws_security_group.k6[0].id
}

resource "aws_iam_role" "k6" {
  count = local.loadtest

  name               = "${local.name}-k6"
  assume_role_policy = data.aws_iam_policy_document.assume_ec2.json
}

resource "aws_iam_role_policy_attachment" "k6_ssm" {
  count = local.loadtest

  role       = aws_iam_role.k6[0].name
  policy_arn = "arn:aws:iam::aws:policy/AmazonSSMManagedInstanceCore"
}

data "aws_iam_policy_document" "read_jwt_secret" {
  count = local.loadtest

  statement {
    actions   = ["ssm:GetParameter"]
    resources = [aws_ssm_parameter.jwt_secret[0].arn]
  }

  statement {
    actions   = ["kms:Decrypt"]
    resources = [data.aws_kms_alias.ssm.target_key_arn]
  }
}

resource "aws_iam_role_policy" "k6_read_jwt_secret" {
  count = local.loadtest

  name   = "read-jwt-secret"
  role   = aws_iam_role.k6[0].id
  policy = data.aws_iam_policy_document.read_jwt_secret[0].json
}

resource "aws_iam_instance_profile" "k6" {
  count = local.loadtest

  name = "${local.name}-k6"
  role = aws_iam_role.k6[0].name
}

resource "aws_instance" "k6" {
  count = local.loadtest

  ami                    = data.aws_ssm_parameter.ami.insecure_value
  instance_type          = var.loadtest_instance_type
  subnet_id              = aws_subnet.public.id
  vpc_security_group_ids = [aws_security_group.k6[0].id]
  iam_instance_profile   = aws_iam_instance_profile.k6[0].name

  instance_initiated_shutdown_behavior = "stop"

  metadata_options {
    http_endpoint               = "enabled"
    http_tokens                 = "required"
    http_put_response_hop_limit = 1
  }

  root_block_device {
    volume_type           = "gp3"
    volume_size           = 20
    encrypted             = true
    delete_on_termination = true
  }

  user_data = templatefile("${path.module}/user_data_k6.sh.tftpl", {
    git_repository    = var.git_repository
    git_ref           = var.git_ref
    max_runtime_hours = var.max_runtime_hours
    k6_version        = local.k6_version
    k6_sha256         = local.k6_sha256
  })
  user_data_replace_on_change = true

  tags = { Name = "${local.name}-k6" }

  depends_on = [
    aws_iam_role_policy.k6_read_jwt_secret,
    aws_iam_role_policy_attachment.k6_ssm,
    aws_route_table_association.public,
  ]
}
