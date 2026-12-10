package com.xkjt.aqjk.auth;

import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;

/** 记住我续登录时按账号名取人（表单登录不走这里，走 {@link LoginAuthenticator}）。 */
public class AqjkUserDetailsService implements UserDetailsService {

    private final UserRepo users;
    private final AuthProperties props;

    public AqjkUserDetailsService(UserRepo users, AuthProperties props) {
        this.users = users;
        this.props = props;
    }

    @Override
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        UserAccount a = users.find(username);
        if (a == null) throw new UsernameNotFoundException("没有这个账号");
        return AqjkUser.of(a, System.currentTimeMillis(), props.passwordMaxAgeDays());
    }
}
