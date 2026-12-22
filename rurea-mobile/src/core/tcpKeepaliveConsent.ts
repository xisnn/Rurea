/** 打开「离开 Wi-Fi 后继续使用」前必须让用户看到的说明；所有入口共用，不能各写各的。 */
const TITLE = '离开 Wi-Fi 后继续使用副屏？';
const EXPOSURE =
  '手机会开放 5555 调试端口，同一网络的其他设备可能发现它。未授权的设备仍需在手机上通过 ADB 授权才能连接。\n\n重启手机后失效，下次在 Wi-Fi 下启动副屏时会重新开放。';

type ShowDialog = (
  title: string,
  body: string,
  buttons: { text: string; style?: 'cancel'; onPress?: () => void }[],
) => void;

export function askTcpKeepaliveConsent(showDialog: ShowDialog, onEnable: () => void, note?: string): void {
  showDialog(TITLE, note ? `${EXPOSURE}\n\n${note}` : EXPOSURE, [
    { text: '取消', style: 'cancel' },
    { text: '开启', onPress: onEnable },
  ]);
}
