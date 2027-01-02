import {useEffect} from 'react';
import {AppState} from 'react-native';
import {listSharedMessages, subscribeSharedMessages} from '../core/shareIntake';
import {useNav} from '../nav/NavHost';

/**
 * 人在设置页时，分享进来的东西落在聊天的输入框里，眼前却什么都没变。
 * 是用户自己把东西交过来的，所以直接回到聊天；收下内容仍由聊天页来做。
 */
export function ShareArrival() {
  const nav = useNav();
  const away = nav.stack.length > 1;
  const {popToRoot} = nav;
  useEffect(() => {
    if (!away) return;
    let live = true;
    const look = () => {
      void listSharedMessages().then(rows => { if (live && rows.length > 0) popToRoot(); }).catch(() => undefined);
    };
    const arrived = subscribeSharedMessages(look);
    const state = AppState.addEventListener('change', next => { if (next === 'active') look(); });
    return () => { live = false; arrived(); state.remove(); };
  }, [away, popToRoot]);
  return null;
}
