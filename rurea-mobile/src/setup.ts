// Install error capture and the Clipboard warning filter before UI modules load.
import { LogBox } from 'react-native';
import { installGlobalErrorCapture } from './core/crashLog';

installGlobalErrorCapture();

LogBox.ignoreLogs(['Clipboard has been extracted']);
