output "instance_id" {
  description = "서버 ID. Session Manager 접속에 쓴다"
  value       = aws_instance.app.id
}

output "app_url" {
  description = "앱 주소. 부팅과 이미지 빌드가 끝날 때까지(약 10분) 응답하지 않는다"
  value       = "http://${aws_instance.app.public_ip}"
}

output "swagger_url" {
  description = "API 문서"
  value       = "http://${aws_instance.app.public_ip}/swagger-ui.html"
}

output "connect_command" {
  description = "서버에 접속하는 명령"
  value       = "aws ssm start-session --target ${aws_instance.app.id} --region ${var.region}"
}

output "grafana_tunnel_command" {
  description = "Grafana를 로컬 3000번 포트로 여는 명령. 실행한 뒤 http://localhost:3000 에 접속한다"
  value       = "aws ssm start-session --target ${aws_instance.app.id} --region ${var.region} --document-name AWS-StartPortForwardingSession --parameters 'portNumber=3000,localPortNumber=3000'"
}

output "boot_log_command" {
  description = "부팅 진행 상황을 보는 명령(접속한 뒤 실행)"
  value       = "sudo tail -f /var/log/waitlist-bootstrap.log"
}

output "app_private_ip" {
  description = "앱 서버의 사설 주소. k6 서버가 이 주소로 부하를 보낸다"
  value       = aws_instance.app.private_ip
}

output "loadtest_instance_id" {
  description = "k6 서버 ID. loadtest_enabled가 false이면 비어 있다"
  value       = one(aws_instance.k6[*].id)
}
