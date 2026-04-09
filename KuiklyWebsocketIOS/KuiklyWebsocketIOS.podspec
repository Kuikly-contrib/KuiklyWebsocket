Pod::Spec.new do |s|
  s.name         = 'KuiklyWebsocketIOS'
  s.version      = '1.0.0'
  s.summary      = 'KuiklyWebsocket iOS native module'
  s.homepage     = 'https://git.woa.com/aspect-aspect/KuiklyWebsocket'
  s.license      = { :type => 'MIT' }
  s.author       = 'aspect'
  s.source       = { :git => '', :tag => s.version.to_s }
  s.platform     = :ios, '14.1'
  s.source_files = '*.{h,m}'
  s.frameworks   = 'Foundation'
end
