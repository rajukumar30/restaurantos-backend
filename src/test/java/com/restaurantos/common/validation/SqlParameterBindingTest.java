package com.restaurantos.common.validation;
import com.restaurantos.modules.auth.repository.AuthDao;
import com.restaurantos.modules.platform.repository.PlatformRestaurantDirectoryDao;
import com.restaurantos.modules.platform.repository.RestaurantOnboardingDao;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import java.util.UUID;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;
class SqlParameterBindingTest {
 private final JdbcTemplate jdbc=mock(JdbcTemplate.class);
 @Test void loginEmailRemainsBoundData(){
  String input="o'neil@example.com";
  new AuthDao(jdbc).findByEmail(input);
  verify(jdbc).query(eq("SELECT id,name,email,password_hash,status FROM app_users WHERE lower(btrim(email))=lower(btrim(?))"),any(RowMapper.class),eq(input));
 }
 @Test void searchRemainsBoundData(){
  String input="O'Neil's Select Café";
  new PlatformRestaurantDirectoryDao(jdbc).list(input,0);
  verify(jdbc).query(argThat(sql->sql.contains("ILIKE '%' || ? || '%'")&&!sql.contains(input)),any(RowMapper.class),eq(input),eq(input),eq(input),eq(0));
 }
 @Test void restaurantNameRemainsBoundData(){
  String name="O'Neil's Select Café";UUID id=UUID.randomUUID();
  new RestaurantOnboardingDao(jdbc).insertTenant(id,name,"oneils","oneils");
  verify(jdbc).update(eq("INSERT INTO tenants (id,name,slug,subdomain) VALUES (?,?,?,?)"),eq(id),eq(name),eq("oneils"),eq("oneils"));
 }
}
