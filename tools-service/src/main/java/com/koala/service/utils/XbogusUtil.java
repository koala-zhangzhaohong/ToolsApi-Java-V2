package com.koala.service.utils;

import com.koala.data.models.xbogus.XbogusDataModel;
import java.io.IOException;

/**
 * @author koala
 * @version 1.0
 * @date 2023/4/9 11:09
 * @description
 */
public class XbogusUtil {
    public static XbogusDataModel encrypt(String url) throws IOException {
        return NodeDouYinSigner.signXbogus(url);
    }
}
