Pod::Spec.new do |s|
  s.name         = 'KuiklyWebsocketIOS'
  s.version      = '1.0.0'
  s.summary      = 'KuiklyWebsocket iOS native module'
  s.homepage     = 'https://github.com/Kuikly-contrib/KuiklyWebsocket'
  s.license      = { :type => 'MIT' }
  s.author       = 'Kuikly'
  s.source       = { :git => 'https://github.com/Kuikly-contrib/KuiklyWebsocket.git', :tag => s.version.to_s }
  s.platform     = :ios, '14.1'
  s.source_files = 'KuiklyWebsocketIOS/**/*.{h,m}'
  s.frameworks   = 'Foundation', 'Network'
  s.dependency 'OpenKuiklyIOSRender', '~> 2.7.0'
end
