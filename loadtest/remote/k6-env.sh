# k6 서버에서 `source`로 불러 쓴다. 앱 서버가 올린 JWT 비밀키로 토큰을 서명하고, 앱 서버의 사설 주소로 부하를 보낸다.
# 필요한 환경 변수: APP_IP
export AWS_DEFAULT_REGION=${AWS_DEFAULT_REGION:-ap-northeast-2}
JWT_SECRET=$(aws ssm get-parameter --with-decryption --name /waitlist/jwt-secret --query Parameter.Value --output text)
export JWT_SECRET
export BASE_URL="http://${APP_IP:?APP_IP가 필요합니다}"
cd /opt/waitlist/src
