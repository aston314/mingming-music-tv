package ui

import "embed"

//go:embed index.html app.css app.js phone.html phone.js assets/support-wechat.png assets/support-alipay.png
var Files embed.FS
